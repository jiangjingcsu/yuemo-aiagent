package com.yuemo.ai.chat.infrastructure.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.session.event.AskTimedOut;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.permission.PermissionAskPort;

import lombok.extern.slf4j.Slf4j;

/**
 * 权限询问协调器（基础设施层）：阻塞-回复机制实现。
 *
 * <p>
 * 实现 {@link PermissionAskPort}，供 infra 的 PlanEnterTool/ExitPlanModeTool 及 ParallelToolCallingManager 编排的 Ask 权限决策调用。 通过
 * {@link EventBus#publish} 推送 {@link PermissionAsked} live 事件到 SSE 流， 阻塞当前线程等待用户通过
 * REST API 回复决策。
 * </p>
 *
 * <p>
 * <b>分层决策</b>：与 {@link YuemoUserQuestionCoordinator} 一致，放 infrastructure 层。 application 层 pom 不引入
 * spring-boot-autoconfigure（无法用 @ConfigurationProperties 注入超时配置）； 本类是技术编排
 * （ConcurrentHashMap + CompletableFuture + SSE 推送），不是业务用例。 超时参数通过
 * {@link BusinessConfigPort} 运行时读取生效快照，PATCH 后立即生效。
 * </p>
 *
 * <p>
 * <b>workspaceId 仅写元信息</b>：PermissionAsked 是 live-only 事件（durable=false），不持久化到 jsonl，
 * 不需要 workspaceId 定位持久化文件。EventBus.publish 统一委托 publishBatch， live 事件不分配 version
 * 也不持久化，仅推送给前端 SSE。
 * </p>
 *
 * <p>
 * <b>双通道恢复</b>（对齐 opencode forSession 模式）：live 事件不持久化，用户刷新页面/切换会话/SSE 断线重连后
 * 收不到历史 PermissionAsked 事件。本协调器在 pendingAsks 内同时保存 PermissionAsked 快照， 通过
 * {@link #listPending(SessionId)} 暴露给接口层 GET 端点，前端 SSE onOpen 后主动拉取重建对话框 UI 状态。
 * </p>
 *
 * <p>
 * <b>session 级 remember 缓存</b>：用户点击"始终允许/始终拒绝"（remember=true）后，同 session 内同工具
 * 下次调用直接命中 {@link #sessionRememberedDecisions} 缓存跳过弹框。不跨 session、不跨重启。
 * </p>
 *
 * <p>
 * <b>公共逻辑抽取</b>：askId 生成与 future 阻塞等待/异常处理走 {@link AskAwaiter} 静态工具方法，
 * 与 {@link YuemoUserQuestionCoordinator} 共用。
 * </p>
 *
 * <p>
 * <b>单入口 publish</b>（设计文档 4.4 节）：所有场景统一走 {@link EventPublisher#publish}，
 * PermissionAsked 是 live-only 事件（durable=false），publish 自动不落盘、不分配 version。
 * {@code childSessionId=null} 表示 main agent 场景，事件推送目标=当前 session；
 * {@code childSessionId!=null} 表示 subagent 场景，参数 sessionId=父 session id，事件透传到父 SSE。
 * </p>
 *
 * <p>
 * 阻塞-回复时序图：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Tool as Tool
 *     participant PAC as YuemoPermissionAskCoordinator
 *     participant EP as EventPublisher
 *     participant FE as 前端
 *     Tool->>PAC: ask(sessionId, childSessionId, workspace, ...)
 *     alt 命中 session 级 remember 缓存
 *         PAC-->>Tool: 直接返回缓存决策（不弹框）
 *     else 未命中缓存
 *         PAC->>PAC: 生成 askId + 创建 PendingEntry(future, snapshot)
 *         PAC->>EP: publish(snapshot, sessionId)
 *         EP->>FE: SSE push session.next.permission.asked
 *         FE->>FE: 展示权限确认对话框
 *         FE->>PAC: POST /api/session/{id}/permission/{askId}/resolve
 *         alt remember=true
 *             PAC->>PAC: 写入 sessionRememberedDecisions 缓存
 *         end
 *         PAC->>PAC: future.complete(decision)
 *         PAC-->>Tool: 返回 PermissionEffect
 *     end
 *     note over FE,PAC: 重连恢复：FE 调用 GET /api/session/{id}/permission
 *     PAC->>FE: 返回 List&lt;PermissionAsked&gt; 快照（按 timestamp 升序）
 *     FE->>FE: 重建对话框 UI（enqueueAsk 内部按 askId 去重）
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class YuemoPermissionAskCoordinator implements PermissionAskPort {

	private static final String LOG_PREFIX = "[PERMISSION-ASK]";

	private final EventPublisher eventPublisher;

	private final BusinessConfigPort businessConfigPort;

	/**
	 * 待回复询问暂存（askId → PendingEntry）。
	 * <p>
	 * PendingEntry 同时持有 future（用于唤醒阻塞线程）和 snapshot（PermissionAsked 原始事件快照，用于
	 * {@link #listPending(SessionId)} 查询）。ask 完成或超时后从 map 移除（见 finally 块）。
	 * </p>
	 */
	private final ConcurrentHashMap<AskId, PendingEntry> pendingAsks = new ConcurrentHashMap<>();

	/**
	 * session 级 remember 缓存（sessionId → (toolName → PermissionEffect)）。
	 * <p>
	 * 用户点击"始终允许/始终拒绝"（remember=true）时写入，同 session 内同工具下次调用直接命中缓存跳过弹框。 不跨
	 * session、不跨重启——切换到另一个 session 或后端重启后仍会正常询问。
	 * </p>
	 * <p>
	 * ponytail: 天花板——session 结束时不主动清理（靠 JVM 生命周期回收）。单 session 缓存条目数 = 工具种类数 （通常 &lt;
	 * 20），内存占用极低。若未来需要主动清理，可加 {@code clearSessionCache(sessionId)} 端口方法 由
	 * SessionLifecycleHandler 调用。
	 * </p>
	 */
	private final ConcurrentHashMap<SessionId, ConcurrentHashMap<String, PermissionEffect>> sessionRememberedDecisions = new ConcurrentHashMap<>();

	/**
	 * 构造权限询问协调器
	 * @param eventPublisher 事件发布器（推送 SSE，由 application 层 EventBus 实现）
	 * @param businessConfigPort 业务配置端口（运行时读取 ask 超时秒数，PATCH 后立即生效）
	 */
	public YuemoPermissionAskCoordinator(EventPublisher eventPublisher, BusinessConfigPort businessConfigPort) {
		this.eventPublisher = eventPublisher;
		this.businessConfigPort = businessConfigPort;
	}

	@Override
	public PermissionEffect ask(SessionId sessionId, SessionId childSessionId, Workspace workspace, TurnId turnId,
			StepId stepId, ToolCallId callId, String toolName, String inputJson)
			throws TimeoutException, InterruptedException {
		// 1. 先查 session 级 remember 缓存：同 session 内用户已选"始终允许/始终拒绝"的工具直接返回缓存决策
		// 缓存 key 仍是 sessionId + toolName：subagent 场景 sessionId=父sid，缓存按父 session 维度
		// （用户感知"这次对话已允许过此工具"）；main agent 场景 sessionId=当前sid，缓存按当前 session 维度
		ConcurrentHashMap<String, PermissionEffect> toolCache = sessionRememberedDecisions.get(sessionId);
		if (toolCache != null) {
			PermissionEffect remembered = toolCache.get(toolName);
			if (remembered != null) {
				log.info("{} 命中 session 级 remember 缓存: session={} tool={} decision={}", LOG_PREFIX, sessionId, toolName,
						remembered);
				return remembered;
			}
		}

		// 2. 未命中缓存，正常走弹框流程
		AskId askId = AskAwaiter.newAskId();

		CompletableFuture<PermissionEffect> future = new CompletableFuture<>();
		// 快照在 publish 前创建，确保 listPending 可见到的快照与 SSE 推送的事件一致
		PermissionAsked snapshot = new PermissionAsked(sessionId, childSessionId, turnId, stepId, askId, callId,
				toolName, inputJson, Instant.now());
		pendingAsks.put(askId, new PendingEntry(future, snapshot));

		try {
			// 单入口 publish（设计文档 4.4 节）：PermissionAsked 是 live-only 事件（durable=false），
			// publish 自动不落盘、不分配 version。subagent 场景 sessionId=父 sid，事件透传到父 SSE；
			// main agent 场景 sessionId=当前 sid，推当前 session SSE。
			eventPublisher.publish(snapshot, sessionId);
			log.info("{} 发起询问: askId={} session={} childSession={} tool={} callId={}", LOG_PREFIX, askId, sessionId,
					childSessionId, toolName, callId);

			// ponytail: 每次询问实时读取生效超时秒数（yml 默认 + json 覆盖），PATCH 后立即可见
			long timeoutSeconds = businessConfigPort.current().chat().ask().timeoutSeconds();
			try {
				return AskAwaiter.awaitReply(askId, future, timeoutSeconds, LOG_PREFIX);
			}
			catch (TimeoutException timeoutEx) {
				// 超时需通知前端关闭弹框：发布 AskTimedOut live 事件（前端按 askId 关闭对应弹框），
				// 再重新抛出，让工具走失败路径（与前端弹框关闭解耦）。
				log.warn("{} 询问超时，通知前端关闭弹框: askId={} timeout={}s", LOG_PREFIX, askId, timeoutSeconds);
				AskTimedOut timedOut = new AskTimedOut(sessionId, askId, Instant.now());
				eventPublisher.publish(timedOut, sessionId);
				throw timeoutEx;
			}
		}
		finally {
			// 确保无论 publish 抛异常还是 awaitReply 超时/中断，entry 都被移除，避免 map 泄漏
			pendingAsks.remove(askId);
		}
	}

	@Override
	public boolean resolve(AskId askId, PermissionEffect decision, boolean remember) {
		PendingEntry entry = pendingAsks.get(askId);
		if (entry == null) {
			log.warn("{} 回复失败：askId 不存在或已超时: {}", LOG_PREFIX, askId);
			return false;
		}
		// remember=true: 写入 session 级缓存，同 session 内同工具下次调用直接命中跳过弹框
		if (remember) {
			SessionId sessionId = entry.snapshot().sessionId();
			String toolName = entry.snapshot().toolName();
			sessionRememberedDecisions.computeIfAbsent(sessionId, k -> new ConcurrentHashMap<>())
				.put(toolName, decision);
			log.info("{} 记住决策（session 级）: session={} tool={} decision={}", LOG_PREFIX, sessionId, toolName, decision);
		}
		entry.future().complete(decision);
		log.info("{} 回复完成: askId={} decision={} remember={}", LOG_PREFIX, askId, decision, remember);
		return true;
	}

	@Override
	public List<PermissionAsked> listPending(SessionId sessionId) {
		// ponytail: 遍历内存 map 按 sessionId 过滤，按 timestamp 升序返回快照列表。
		// 天花板：O(n) 扫描所有 pending（n=全局 pending 总数，单实例并发工具数通常 < 100）；
		// 若未来跨实例或 pending 规模显著增长，可改为按 sessionId 建二级索引 Map<String, List<PendingEntry>>。
		List<PermissionAsked> result = new ArrayList<>();
		for (PendingEntry entry : pendingAsks.values()) {
			if (sessionId.equals(entry.snapshot().sessionId())) {
				result.add(entry.snapshot());
			}
		}
		result.sort(Comparator.comparing(PermissionAsked::timestamp));
		return result;
	}

	/**
	 * PendingEntry：同时持有 future 和事件快照的内部值对象。
	 *
	 * @param future 阻塞唤醒 future（resolve 时 complete）
	 * @param snapshot PermissionAsked 事件快照（与 SSE 推送的事件同一份，listPending 返回此快照）
	 */
	private record PendingEntry(CompletableFuture<PermissionEffect> future, PermissionAsked snapshot) {
	}

}
