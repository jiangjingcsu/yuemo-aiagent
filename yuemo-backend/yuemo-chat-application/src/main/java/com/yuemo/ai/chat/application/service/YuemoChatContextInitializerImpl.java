package com.yuemo.ai.chat.application.service;

import java.util.List;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.SessionUsage;
import com.yuemo.ai.chat.domain.port.gateway.ChatContextInitializer;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.store.EventStore;

import org.springframework.stereotype.Component;

/**
 * ChatContext 初始化器实现 —— MessageStore 同步订阅者注册 + 历史事件回放。
 * <p>
 * 在 {@code ChatContextAssembler.initialize} 创建 ChatContext 之后调用，负责：
 * </p>
 * <ol>
 * <li>注册 {@code ChatContext.MessageStore} 为 EventBus 同步订阅者（LLM 视图实时更新）</li>
 * <li>从事件流全量回放历史事件到 MessageStore（含压缩基线处理）</li>
 * <li>提供 {@link #replayHistory} 供 application 层读模型（SessionProjector）回放查询</li>
 * </ol>
 * <p>
 * <b>读模型解耦</b>：本实现不感知 SessionProjector。读模型的订阅注册 + 历史回放由 application 层
 * 直接依赖 EventStore（loadAfter）自行完成。
 * </p>
 * <p>
 * <b>回放策略</b>（按设计文档 6.6）：
 * </p>
 * <ul>
 * <li>LLM 视图（MessageStore）：以最后一条 CompactionEnded 为界重建
 * <ul>
 * <li>存在历史压缩且 {@code tailStartSeq != null}：{@code initializeWithCompaction} 注入压缩基线 +
 * 通过 {@code tailStartSeq} 定位回放起点，恢复 recent 原文 + 新消息，保证重启后视图与运行时一致</li>
 * <li>存在历史压缩且 {@code tailStartSeq == null}（recent 为空）：注入压缩基线 + 回放 CompactionEnded 之后事件</li>
 * <li>无压缩历史：全量回放</li>
 * </ul>
 * </li>
 * </ul>
 * <p>
 * <b>子 session 路径</b>：主/子 session 的事件流路径由 {@link EventStore} 实现内部通过 SessionPathCache
 * 决定，本类无需区分，统一调用 {@code eventStore.loadAfter(sessionId, 0)}。
 * </p>
 * <p>
 * <b>依赖边界</b>：注入 {@link EventStore}（事件流加载）+ {@link SessionRepository}
 * （usage 快照加载，{@link #initializeSessionUsage} 用）。 ponytail: 计划只要求注入 EventStore，
 * 但 initializeSessionUsage 需要 loadUsageSnapshot——该方法是 SessionRepository 的端口契约，
 * 不应混入 EventStore，因此双注入是最简且最贴合端口边界的方案。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SR as SessionRuntime
 *     participant Init as YuemoChatContextInitializerImpl
 *     participant EB as EventBus
 *     participant Store as EventStore
 *     participant Repo as SessionRepository
 *     participant MS as MessageStore
 *
 *     SR->>Init: initialize(ctx, sessionId)
 *
 *     Init->>EB: registerSyncSubscriber(sessionId, messageStore::applyEvents)
 *
 *     Init->>Store: loadAfter(sessionId, 0)
 *     Store-->>Init: List<EventEnvelope>
 *
 *     alt 存在 CompactionEnded
 *         Init->>MS: initializeWithCompaction(lastCompaction)
 *         opt tailStartSeq != null
 *             Init->>MS: applyEvents(loadAfter(sessionId, tailStartSeq-1)) // recent 原文 + 新事件
 *         end
 *     else 无压缩历史
 *         Init->>MS: applyEvents(allEnvelopes)
 *     end
 *
 *     SR->>SR: 自行注册 Projector 订阅 + projectIncremental
 *
 *     SR->>Init: initializeSessionUsage(sessionId)
 *     Init->>Repo: loadUsageSnapshot(sessionId)
 *     Repo-->>Init: Optional<UsageSnapshot>
 *     Init->>EB: registerSyncSubscriber(sessionId, usage::applyEvents)
 * ```
 * @formatter:on
 */
@Component
public class YuemoChatContextInitializerImpl implements ChatContextInitializer {

	private final EventStore eventStore;

	private final SessionRepository sessionRepository;

	private final EventBus eventBus;

	public YuemoChatContextInitializerImpl(EventStore eventStore, SessionRepository sessionRepository,
			EventBus eventBus) {
		this.eventStore = eventStore;
		this.sessionRepository = sessionRepository;
		this.eventBus = eventBus;
	}

	@Override
	public void initialize(ChatContext ctx, SessionId sessionId) {
		// 1. 注册同步订阅者：MessageStore 通过 EventBus.SyncSubscriber 接收运行时事件
		// ponytail: 用方法引用直接作为 SyncSubscriber 函数式接口的实现（签名一致：List<EventEnvelope> -> void）
		// MessageStore 是 ChatContext 的内部值对象，外部不直接持有其引用，通过 ctx::applyEvents 委托
		eventBus.registerSyncSubscriber(sessionId, ctx::applyEvents);
		// 2. 回放历史事件到 MessageStore（含压缩基线处理），与 replayHistory 共用同一逻辑
		replayHistory(ctx, sessionId);
	}

	@Override
	public void replayHistory(ChatContext ctx, SessionId sessionId) {
		// 从事件流全量读取历史事件（afterVersion=0 表示从头）
		List<EventEnvelope> allEvents = loadAllEnvelopes(sessionId);
		if (allEvents.isEmpty()) {
			return;
		}

		// LLM 视图：以最后一条 CompactionEnded 为界，注入压缩基线 + 回放近端原文与新事件
		int lastCompactionIdx = -1;
		CompactionEnded lastCompaction = null;
		for (int i = 0; i < allEvents.size(); i++) {
			SessionEvent event = allEvents.get(i).data();
			if (event instanceof CompactionEnded ce) {
				lastCompactionIdx = i;
				lastCompaction = ce;
			}
		}

		// lastCompaction != null 即保证 lastCompactionIdx >= 0（两者在循环中同步赋值）
		if (lastCompaction != null) {
			// 注入压缩摘要基线
			ctx.initializeWithCompaction(lastCompaction);

			Long tailStartSeq = lastCompaction.tailStartSeq();
			if (tailStartSeq != null) {
				// recent 非空：从 tailStartSeq 精确定位回放起点（跳过前 tailStartSeq-1 行，返回 seq >=
				// tailStartSeq
				// 的所有事件），一次性加载「recent 原文事件 + CompactionEnded 之后的新事件」。
				// applyEvents 的 default 分支会跳过 CompactionEnded，故两者可安全一起回放，
				// 使重启后 LLM 视图与运行时完全一致：[CompactionMessage] + [recent 原文] + [新消息]。
				List<EventEnvelope> eventsToReplay = eventStore.loadAfter(sessionId, tailStartSeq - 1);
				ctx.applyEvents(eventsToReplay);
			}
			else {
				// recent 为空：只回放 CompactionEnded 之后的事件
				List<EventEnvelope> recentEvents = allEvents.subList(lastCompactionIdx + 1, allEvents.size());
				ctx.applyEvents(recentEvents);
			}
		}
		else {
			// 无压缩历史：全量回放
			ctx.applyEvents(allEvents);
		}
	}

	@Override
	public SessionUsage initializeSessionUsage(SessionId sessionId) {

		// 1. 从 meta 加载 usage 快照（持久化基线）
		// ponytail: 不回放事件流历史事件——避免与 meta 已持久化的 sessionTotals 重复累加。
		// 崩溃场景下进行中 turn 的内存增量丢失（StepEnded 事件已在事件流，可手动恢复，但不自动回放）。
		// 注：loadUsageSnapshot 通过 SessionPathCache 反查路径，主/子 session 均可正确读取。
		SessionUsage usage = sessionRepository.loadUsageSnapshot(sessionId)
			.map(SessionUsage::reconstitute)
			.orElseGet(() -> SessionUsage.create(sessionId));

		// 2. 注册为 EventBus 同步订阅者——运行时事件（StepEnded/TurnEnded/TurnFailed）
		// 由 EventBus 同步通知实时累加到内存账本
		eventBus.registerSyncSubscriber(sessionId, usage::applyEvents);

		return usage;
	}

	/**
	 * 加载指定 session 的全部历史事件。
	 * <p>
	 * 主/子 session 路径由 EventStore 实现内部通过 SessionPathCache 决定，统一调用
	 * {@code loadAfter(sessionId, 0L)}。
	 * </p>
	 */
	private List<EventEnvelope> loadAllEnvelopes(SessionId sessionId) {
		return eventStore.loadAfter(sessionId, 0L);
	}

}
