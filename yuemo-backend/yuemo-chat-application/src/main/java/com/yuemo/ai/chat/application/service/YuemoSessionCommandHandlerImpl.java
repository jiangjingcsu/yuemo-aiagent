package com.yuemo.ai.chat.application.service;

import java.time.Instant;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.session.event.CompactionFailed;
import com.yuemo.ai.chat.domain.model.session.event.CompactionStarted;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.AgentResolver;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextAssembler;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextInitializer;
import com.yuemo.ai.chat.domain.port.gateway.CompactionCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.SessionCommandHandler;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 会话命令处理器实现，当前支持手动压缩。
 * <p>
 * 用户点击按钮触发，在 turn 之间执行。通过 {@code tryAcquireBusy} 校验 session 非 busy， 从 per-session
 * {@link ChatContext} 取压缩输入，调用 {@link ChatContext#compactManually} 统一入口生成摘要， 以
 * {@link CompactionStarted}/{@link CompactionEnded}/{@link CompactionFailed} 事件序列持久化并推送。
 * </p>
 * <p>
 * <b>压缩不建模为 turn</b>（对齐 opencode/Claude Code：压缩是上下文管理操作，非对话单元）：不发
 * TurnStarted/TurnEnded/TurnFailed，压缩事件流独立闭合（Started → Ended/Failed）。压缩产生的
 * CompactionMessage 由前端独立渲染，不依赖 turn 聚合。压缩失败时吞掉异常让 Controller 返回 200，前端通过
 * SSE 事件流感知失败。
 * </p>
 * <p>
 * compactionTurnId 保留为「压缩操作关联 ID」（非 turn 生命周期标识）：裁剪事件（ToolResultsBudgeted 等）
 * 与 {@link CompactionEnded} 的事件契约要求 turnId 非空，回放侧仅按 callId/compactionId 消费，不读
 * turnId。
 * </p>
 * <p>
 * <b>统一压缩入口</b>：调用 {@link ChatContext#compactManually} 复用 CompactionEngine 内部逻辑（调压缩内核 →
 * replaceByCompaction 同步重组 MessageStore → 重置游标 → 发 CompactionEnded durable 事件）。CompactionEnded
 * 由 CompactionEngine 内部的 {@code EventPublisher} 统一发送， 调用方不再手动发，避免重复。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["compact(sessionId)"] --> B{tryAcquireBusy?}
 *     B -- 失败 --> C["抛 BusinessException(SESSION_COMPACTING)"]
 *     B -- 成功 --> D["sessionRepository.loadMeta"]
 *     D --> E{runtime.chatContext() == null?}
 *     E -- 是 --> F["log: 未初始化, return"]
 *     E -- 否 --> G{messages.isEmpty?}
 *     G -- 是 --> F2["log: 无消息可压缩, return"]
 *     G -- 否 --> H["构造 CompactionCallbacks<br/>onStarted→CompactionStarted<br/>onEnded→noop"]
 *     H --> I["chatContext.compactManually(compactionMessageId, compactionTurnId, callbacks)"]
 *     I -- 成功 --> J["CompactionEnded 由 compactManually 内部发<br/>压缩事件流独立闭合"]
 *     I -- summary 为空 --> J2["发 CompactionFailed(COMPACT_SKIPPED)"]
 *     I -- 异常 --> J3["发 CompactionFailed(COMPACT_FAILED)（吞掉异常）"]
 *     J --> L["releaseBusy"]
 *     J2 --> L
 *     J3 --> L
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoSessionCommandHandlerImpl implements SessionCommandHandler {

	private final SessionRepository sessionRepository;

	private final EventBus eventBus;

	private final SessionRuntimeRegistry runtimeRegistry;

	private final ChatContextAssembler contextAssembler;

	private final ChatContextInitializer chatContextInitializer;

	private final AgentResolver agentResolver;

	private final ToolRegistry toolRegistry;

	public YuemoSessionCommandHandlerImpl(SessionRepository sessionRepository, EventBus eventBus,
			SessionRuntimeRegistry runtimeRegistry, ChatContextAssembler contextAssembler,
			ChatContextInitializer chatContextInitializer, AgentResolver agentResolver, ToolRegistry toolRegistry) {
		this.sessionRepository = sessionRepository;
		this.eventBus = eventBus;
		this.runtimeRegistry = runtimeRegistry;
		this.contextAssembler = contextAssembler;
		this.chatContextInitializer = chatContextInitializer;
		this.agentResolver = agentResolver;
		this.toolRegistry = toolRegistry;
	}

	@Override
	public void compact(SessionId sessionId, Workspace workspace) {
		// 1. 校验 session 非 busy（CAS 抢占，压缩结束后释放）
		SessionRuntimeRegistry.SessionRuntimeEntry entry = runtimeRegistry.getOrCreateEntry(sessionId);
		if (!entry.execution().tryAcquireBusy()) {
			throw new BusinessException(AppError.SESSION_COMPACTING, sessionId);
		}

		try {
			// 2. 获取会话信息（Session 不存在则抛 BusinessException(SESSION_NOT_FOUND)）
			Session session = sessionRepository.loadMeta(sessionId)
				.orElseThrow(() -> new BusinessException(AppError.SESSION_NOT_FOUND, sessionId));

			// 3. turn 空闲时无常驻 ChatContext 容器，临时构建 ChatContext（组装 + 注册同步订阅 + 回放历史事件）
			// messages 为空表示会话从未发起过 turn 或无消息可压缩
			ModelSelector modelSelector = session.resolveOrThrowModel(null, null);
			AgentDefinition agent = agentResolver.resolve(session, null, workspace);
			ToolWhitelist toolWhitelist = ToolWhitelist.all(toolRegistry.allToolNames());
			ChatContext context = contextAssembler.initialize(sessionId, workspace, modelSelector, agent, toolWhitelist,
					SystemPromptContext.MAIN_SESSION_DEPTH, session.toolMode(), session.dynamicToolNames());
			chatContextInitializer.initialize(context, sessionId);
			if (context.messages().isEmpty()) {
				log.info("[compaction] Session {} 无消息可压缩", sessionId);
				return;
			}

			// 4. 生成压缩操作关联 ID（非 turn 生命周期标识：不发 TurnStarted/TurnEnded/TurnFailed，
			// 压缩事件流独立闭合。turnId 仅满足裁剪事件与 CompactionEnded 的事件契约）
			TurnId compactionTurnId = TurnId.create();
			CompactionId compactionMessageId = CompactionId.create();

			try {
				// 5. 构造 CompactionCallbacks
				// - onStarted → 发 CompactionStarted（durable，落盘 + SSE 推送）
				// - onEnded → noop（CompactionEnded 由 compactManually 内部 eventPublisher
				// 统一发，避免重复）
				CompactionCallbacks callbacks = new CompactionCallbacks() {
					@Override
					public void onStarted(CompactionId compactionMessageId) {
						eventBus.publish(new CompactionStarted(sessionId, compactionTurnId, null, compactionMessageId,
								CompactionReason.MANUAL.code(), Instant.now()), sessionId);
					}

					@Override
					public void onEnded(String summary, CompactionId compactionMessageId, Long tailStartSeq) {
						// noop: CompactionEnded 由 compactManually 内部 eventPublisher 统一发送
					}
				};

				// 6. 调用 compactManually 统一入口
				// 内部完整执行：前置裁剪（Layer 0 + Layer 1，与自动压缩一致）→ 调压缩内核 → replaceByCompaction
				// 同步重组 MessageStore → 重置游标 → 发 CompactionEnded durable 事件（落盘 + 同步通知
				// SyncSubscriber）。
				// cwd 透传给 Layer 0 预算裁剪落盘用。
				boolean compacted = context.compactManually(compactionMessageId, compactionTurnId, modelSelector,
						callbacks, workspace.cwd());

				if (!compacted) {
					// summary 为空：无需压缩（messages 为空或压缩内核未产出 summary）。
					// 发 CompactionFailed 闭合压缩语义（与 CompactionStarted 配对，避免事件流残留孤立事件）。
					// 错误码 COMPACT_SKIPPED 供前端按 code 做差异化提示。
					log.info("[compaction] Session {} 手动压缩未执行（summary 为空）", sessionId);
					eventBus.publish(new CompactionFailed(sessionId, compactionTurnId, compactionMessageId,
							CompactionReason.MANUAL.code(), ErrorInfo.from(AppError.COMPACT_SKIPPED), Instant.now()),
							sessionId);
					return;
				}

				log.info("[compaction] Session {} 手动压缩完成: compactionMessageId={}", sessionId, compactionMessageId);
			}
			catch (Exception e) {
				// 压缩失败：发 CompactionFailed 闭合压缩语义。
				// 吞掉异常让 Controller 返回 200，前端通过 SSE 事件流感知失败（事件驱动模式）。
				log.error("[compaction] Session {} 手动压缩失败", sessionId, e);
				// ponytail: 不直接用 e.getMessage() 作为前端消息——压缩失败可能是 LLM 返回非法 JSON / 文件 IO 异常
				// 等内部诊断信息，泄露给前端无诊断价值。原始异常已通过 log.error 留痕。
				ErrorInfo compactError = ErrorInfo.from(AppError.COMPACT_FAILED);
				eventBus.publish(new CompactionFailed(sessionId, compactionTurnId, compactionMessageId,
						CompactionReason.MANUAL.code(), compactError, Instant.now()), sessionId);
			}
		}
		// ponytail: releaseBusy 必须在外层 finally——内层 try 之前的 loadMeta/contextAssembler 抛异常时
		// 也要释放 busy，否则 session 永久卡在 busy 状态
		finally {
			entry.execution().releaseBusy();
		}
	}

}
