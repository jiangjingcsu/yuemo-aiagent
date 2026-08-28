package com.yuemo.ai.chat.application.service;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.domain.model.capability.skill.ReferenceMarker;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.event.SessionTitleUpdated;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.TitleGenerator;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * 会话标题生成器实现。
 * <p>
 * 收到首条 prompt 时由 {@link ChatStreamOrchestrator#doStart} 触发（session 尚无标题时）， 异步生成会话标题。
 * 当前为临时策略：直接截取首条用户消息前
 * {@value #TEMP_TITLE_LENGTH} 个字作为标题（零 LLM 开销、零外部依赖）， 后续接入 LLM 生成时替换
 * {@link #computeTitle} 内部实现即可，端口与调用链不变。
 * 拿到标题后调 {@link Session#updateTitle} 直接返回 {@link SessionTitleUpdated} 事件， 经
 * {@link EventBus#publish} 发布（落盘 + SSE 推送），最后 {@link SessionRepository#saveMeta} 持久化会话元信息。
 * </p>
 * <p>
 * 异步执行：用 {@link CompletableFuture#runAsync} 投递到 ForkJoinPool， 不阻塞调用方（ChatStreamOrchestrator.doStart）。
 * 标题生成失败仅 log.warn，不抛出异常——标题是非关键路径，失败不应影响主对话流。
 * </p>
 * <p>
 * 标题生成流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["ChatStreamOrchestrator.doStart"] -->|触发| B["generate(session, firstUserMessage, workspace)"]
 *     B --> C["CompletableFuture.runAsync 投递异步任务"]
 *     C --> D["doGenerate"]
 *     D --> E["computeTitle 截取前 10 字<br/>（后续接 LLM）"]
 *     E --> F{G title 非空?}
 *     F -- 否 --> G["log.warn 跳过更新"]
 *     F -- 是 --> H["session.updateTitle 直接返回 SessionTitleUpdated<br/>（直接改传入的当前 turn 实例）"]
 *     H --> I["eventBus.publish 发布事件<br/>落盘 + SSE 推送"]
 *     I --> J["sessionRepository.saveMeta 持久化"]
 *     J --> L["log.info 完成"]
 *     D -.异常.-> M["log.warn 不抛出"]
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Component
@Slf4j
public class TitleGeneratorImpl implements TitleGenerator {

	/** 临时策略：首条消息截取前多少字作为标题 */
	private static final int TEMP_TITLE_LENGTH = 10;

	private final SessionRepository sessionRepository;

	private final EventBus eventBus;

	public TitleGeneratorImpl(SessionRepository sessionRepository, EventBus eventBus) {
		this.sessionRepository = sessionRepository;
		this.eventBus = eventBus;
	}

	@Override
	public void generate(Session session, String firstUserMessage, Workspace workspace) {
		// 异步执行，不阻塞调用方（ChatStreamOrchestrator.doStart）
		// ponytail: workspace 参数当前未使用，保留供后续扩展（如基于 cwd 的路径解析）
		CompletableFuture.runAsync(() -> doGenerate(session, firstUserMessage, workspace));
	}

	/**
	 * 实际执行标题生成与更新。
	 * <p>
	 * 同步执行：计算 title → 直接对传入 session 调 updateTitle 返回事件 → publish 发布 → saveMeta 持久化。所有异常仅
	 * log.warn，不抛出。
	 * </p>
	 * <p>
	 * <b>必须直接操作传入的 session 实例</b>：当前 turn 的 session 随容器装载，turn 结束由 persistUsageSnapshot 用
	 * 同一实例持久化。若此处再 loadMeta 出新实例更新标题，turn 结束持久化会用 title 仍为 null 的实例覆盖文件，导致标题
	 * 丢失。直接改传入实例即可保证无论异步与 turn 结束谁先落盘，最终文件都带标题。
	 * </p>
	 * @param session 当前 turn 的会话聚合根（直接操作该实例）
	 * @param firstUserMessage 首条用户消息文本
	 * @param workspace 工作区聚合根（保留供持久化路径解析）
	 */
	private void doGenerate(Session session, String firstUserMessage, Workspace workspace) {
		try {
			// 1. 计算标题（临时截前 10 字；后续接 LLM 时替换 computeTitle 内部实现）
			String title = computeTitle(firstUserMessage);
			if (title.isEmpty()) {
				log.warn("[title] Session {} 标题生成为空，跳过更新", session.id());
				return;
			}

			// 2. 直接对传入的当前 turn 实例调 updateTitle 返回 SessionTitleUpdated 事件
			SessionTitleUpdated titleEvent = session.updateTitle(title);

			// 3. 直接发布事件到 EventBus（落盘 + SSE 推送 + 同步通知）
			eventBus.publish(titleEvent, session.id());

			// 4. 持久化 session 元信息（title 字段已由 updateTitle 更新）
			sessionRepository.saveMeta(session);

			log.info("[title] Session {} 标题已更新: {}", session.id(), title);
		}
		catch (Exception e) {
			// 标题生成失败不影响主对话流，仅 log.warn
			log.warn("[title] Session {} 标题生成失败: {}", session.id(), e.getMessage(), e);
		}
	}

	/**
	 * 计算会话标题（临时策略：截取首条消息前 {@value #TEMP_TITLE_LENGTH} 个字）。
	 * <p>
	 * ponytail: 后续接入 LLM 生成时，仅需替换本方法内部实现（如走 HiddenAgentExecutor 调用 title hidden
	 * agent），端口与调用链不变；当前用截取保证零外部依赖、零 LLM 开销。
	 * </p>
	 * @param firstUserMessage 首条用户消息文本
	 * @return 计算出的标题；空串表示无效输入（null/空白）
	 */
	private String computeTitle(String firstUserMessage) {
		if (firstUserMessage == null || firstUserMessage.isBlank()) {
			return "";
		}
		// 先剥离引用标记（保留引用对象名，避免 <yuemo_ref> XML 泄漏进标题），再截取前 10 字
		String stripped = ReferenceMarker.strip(firstUserMessage).strip();
		if (stripped.isEmpty()) {
			return "";
		}
		return stripped.length() <= TEMP_TITLE_LENGTH ? stripped : stripped.substring(0, TEMP_TITLE_LENGTH);
	}

}
