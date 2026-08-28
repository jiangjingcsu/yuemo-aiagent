package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;

/**
 * ChatContext 初始化器端口 —— 在 {@link ChatContextAssembler#initialize} 之后，负责 MessageStore 同步订阅者注册
 * + 历史事件回放。
 * <p>
 * <b>职责</b>（按设计文档 6.7，瘦身后）：
 * </p>
 * <ol>
 * <li>注册 {@code ChatContext.MessageStore} 为 EventBus 同步订阅者（LLM 视图实时更新）</li>
 * <li>从事件流全量回放历史事件到 MessageStore（含压缩基线处理）</li>
 * <li>初始化 {@link SessionUsage}：从 meta 加载 usage 快照重建 + 注册为 EventBus 同步订阅者</li>
 * </ol>
 * <p>
 * <b>角色定位</b>：domain port，由 application 层实现。负责"事件流 SSOT"的初始建立——MessageStore（LLM
 * 视图）通过同步订阅者接收运行时事件，初始状态由本接口从事件流全量回放填充。SessionUsage 的初始状态从 meta
 * 加载（持久化基线），不回放历史事件（避免与已持久化的 sessionTotals 重复累加）。
 * </p>
 * <p>
 * <b>读模型解耦</b>：本端口不感知前端视图读模型（SessionProjector）。读模型的订阅注册 + 历史回放由
 * application 层直接依赖 EventStore（loadAfter）自行完成，保持 domain 端口纯净。
 * </p>
 * <p>
 * 路径定位由 EventStore/SessionRepository 实现内部解决（文件式存储实现通过 SessionPathCache 等机制），本端口签名不携带
 * Workspace。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SR as SessionRuntime
 *     participant Init as ChatContextInitializer
 *     participant EB as EventBus
 *     participant MS as MessageStore
 *     participant SU as SessionUsage
 *     participant Store as EventStore
 *     participant Repo as SessionRepository
 *
 *     Note over SR: session 创建/首次 turn
 *     SR->>Init: initialize(ctx, sessionId)
 *
 *     Init->>EB: registerSyncSubscriber(sessionId, messageStore::applyEvents)
 *
 *     Init->>Store: loadAfter(sessionId, 0)
 *     Store-->>Init: List<EventEnvelope>
 *
 *     alt 存在 CompactionEnded
 *         Init->>MS: initializeWithCompaction(lastCompaction)
 *         Init->>MS: applyEvents(events after lastCompaction)
 *     else 无压缩历史
 *         Init->>MS: applyEvents(allEnvelopes)
 *     end
 *
 *     SR->>SR: 自行注册 Projector 订阅 + projectIncremental
 *
 *     SR->>Init: initializeSessionUsage(sessionId)
 *     Init->>Repo: loadUsageSnapshot(sessionId)
 *     Repo-->>Init: Optional<UsageSnapshot>
 *     alt 存在历史 usage 快照
 *         Init->>SU: SessionUsage.reconstitute(snapshot)
 *     else 新会话
 *         Init->>SU: SessionUsage.create(sessionId)
 *     end
 *     Init->>EB: registerSyncSubscriber(sessionId, usage::applyEvents)
 *     Init-->>SR: 返回 SessionUsage
 * ```
 * @formatter:on
 */
public interface ChatContextInitializer {

	/**
	 * 初始化已构建的 ChatContext：注册 MessageStore 同步订阅者 + 回放历史事件。
	 * <p>
	 * 调用时机：{@link ChatContextAssembler#initialize} 创建 ChatContext 之后立即调用。 调用后 ChatContext
	 * 的 MessageStore 持有完整历史消息（含压缩基线）。
	 * </p>
	 * <p>
	 * <b>不处理前端视图读模型</b>：SessionProjector 的订阅注册 + 历史回放由调用方（application 层）通过
	 * EventStore（loadAfter）自行完成，本端口不感知读模型。
	 * </p>
	 * <p>
	 * <b>使用场景</b>：仅在 turn 开始时调用——MessageStore 需要注册为 EventBus 同步订阅者以接收后续运行时 事件。turn
	 * 空闲期的临时查询（如 getContextInfo）应改调 {@link #replayHistory}，避免注册订阅造成泄漏。
	 * </p>
	 * @param ctx 已构建的 ChatContext（组件就绪，MessageStore.messages 为空）
	 * @param sessionId 会话 ID（用于 EventBus 同步订阅者注册 + 事件流路径定位）
	 */
	void initialize(ChatContext ctx, SessionId sessionId);

	/**
	 * 仅回放历史事件到 ChatContext 的 MessageStore，不注册 EventBus 同步订阅者。
	 * <p>
	 * 与 {@link #initialize} 的唯一差异：<b>不调用
	 * {@code EventBus.registerSyncSubscriber}</b>。回放逻辑完全一致——从事件流全量读取，处理最后一条
	 * {@link CompactionEnded} 压缩基线，回放压缩点之后的近端事件 （或无压缩历史时全量回放）。
	 * </p>
	 * <p>
	 * <b>使用场景</b>：turn 空闲期的临时查询（如 {@code getContextInfo} 临时构建 ChatContext 用于读
	 * snapshot/systemSections/messages）。这些场景下 ChatContext 仅作查询用途，无需接收后续运行时事件，因此
	 * 不应注册订阅——避免 EventBus 订阅者列表随查询次数线性增长（无法 per-subscriber 取消）。
	 * </p>
	 * <p>
	 * <b>不处理前端视图读模型</b>：与 {@link #initialize} 一致，SessionProjector 的订阅注册 + 历史回放由调用方
	 * （application 层）直接依赖 EventStore 完成，本端口不感知读模型。
	 * </p>
	 * @param ctx 已构建的 ChatContext（组件就绪，MessageStore.messages 为空）
	 * @param sessionId 会话 ID（仅用于事件流路径定位，不注册订阅）
	 */
	void replayHistory(ChatContext ctx, SessionId sessionId);

	/**
	 * 初始化 SessionUsage：从 meta 加载 usage 快照重建 + 注册为 EventBus 同步订阅者。
	 * <p>
	 * 调用时机：{@link #initialize} 之后立即调用，首次 turn 时一次性创建。后续 turn 直接复用
	 * {@code SessionRuntime.sessionUsage()}——SessionUsage 已通过同步订阅收到后续事件实时累加。
	 * </p>
	 * <p>
	 * <b>不回放历史事件</b>：SessionUsage 的持久化基线在 meta 的 usage 节点，重启时直接重建。 崩溃场景下进行中 turn
	 * 的内存增量丢失（StepEnded 事件已在事件流，可手动恢复，但 SessionUsage 不自动回放避免与 sessionTotals 重复累加）。
	 * </p>
	 * @param sessionId 会话 ID（用于 EventBus 同步订阅者注册 + meta 路径定位）
	 * @return 已注册为 EventBus 同步订阅者的 SessionUsage 实例（由 SessionRuntime 持有）
	 */
	SessionUsage initializeSessionUsage(SessionId sessionId);

}
