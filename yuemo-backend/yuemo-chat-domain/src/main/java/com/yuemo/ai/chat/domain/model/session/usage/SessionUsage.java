package com.yuemo.ai.chat.domain.model.session.usage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * Session 用量聚合根 —— per-session 常驻的 token 与费用账本。
 * <p>
 * 独立领域聚合根，由 {@code SessionRuntime} 持有（类似 {@code ChatContext}），通过
 * {@code EventBus.SyncSubscriber} 同步订阅事件流自动驱动累加，
 * 无需应用层手动调用统计方法。
 * </p>
 *
 * <p><b>三层账本结构</b>：</p>
 * <ul>
 * <li>{@link SessionUsage} —— session 维度（所有 turn 累计，持久化基线）</li>
 * <li>{@link TurnUsage} —— turn 维度（一个 turn = 一次用户输入 + 一次 AI 回复）</li>
 * <li>{@link StepUsage} —— step 维度（一个 step 内含 ownUsage）</li>
 * </ul>
 *
 * <p><b>事件处理规则</b>：</p>
 * <ul>
 * <li>{@link StepEnded} → 累加到对应 turn + step 的 ownUsage + sessionTotals</li>
 * <li>{@link TurnEnded} / {@link TurnFailed} → 标记 turn 完成（用于持久化时识别"已完成 turn"）</li>
 * <li>其他事件 → 忽略</li>
 * </ul>
 * <p>
 * <b>subagent 计费</b>：subagent 执行归属子 session，子 session 有独立的 SessionUsage 记账。
 * 父 session 的 SessionUsage 不再上卷 subagentUsages；前端展示总 usage 时通过 childSessionId
 * 关联查询子 session 的 usage 接口。
 * </p>
 *
 * <p><b>持久化时机</b>：turn 结束时由 {@code ChatStreamOrchestrator} 调用 {@code saveMeta(session, sessionUsage)}
 * 一次性写入会话元信息。turn 进行中的内存增量不写盘，崩溃丢失但 StepEnded 事件已在事件流可手动恢复。</p>
 *
 * <p><b>线程安全</b>：{@link ReentrantLock} 保护，因为 {@link #snapshot()} 可能被 HTTP 线程读，
 * {@link #applyEvents} 被 EventBus 同步通知调用。</p>
 *
 * <p>选 {@link ReentrantLock} 而非 {@code synchronized}：本组件作为 EventBus 同步订阅者运行在 chat-stream
 * 虚拟线程上；{@code synchronized} 在持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，{@link ReentrantLock} 不触发 pinning。</p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant EB as EventBus
 *     participant SU as SessionUsage
 *
 *     Note over SU: session 创建时
 *     SU->>SU: create(sessionId) 或 reconstitute(snapshot)
 *
 *     Note over EB,SU: 运行时（同步通知）
 *     EB->>SU: applyEvents(envelopes)
 *     SU->>SU: 遍历事件 → 派发到 onStepEnded/onTurnEnded
 *     SU->>SU: StepEnded → turn.step.ownUsage += delta
 *     SU->>SU: TurnEnded → turn.finishedAt = ts
 *
 *     Note over SU: turn 结束时
 *     SU-->>Orchestrator: snapshot() 不可变快照
 *     Orchestrator->>Repo: saveMeta(session, snapshot)
 * ```
 * @formatter:on
 */
public final class SessionUsage {

	/**
	 * 互斥锁。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：详见类注释。
	 * </p>
	 */
	private final ReentrantLock lock = new ReentrantLock();

	private final SessionId sessionId;

	/** 所有 turn 的账本，key=turnId */
	private final Map<TurnId, TurnUsage> turns = new LinkedHashMap<>();

	/** session 级累计用量（所有 turn 之和，持久化基线） */
	private UsageTotals sessionTotals = UsageTotals.zero();

	private SessionUsage(SessionId sessionId) {
		this.sessionId = sessionId;
	}

	/**
	 * 创建空账本（新 session 用）。
	 * @param sessionId 会话 ID
	 * @return 空 SessionUsage 实例
	 */
	public static SessionUsage create(SessionId sessionId) {
		return new SessionUsage(sessionId);
	}

	/**
	 * 从持久化快照重建账本（重启时用）。
	 * <p>
	 * 仅恢复已完成 turn 的账本和 session 级累计。若重启时存在"未结束 turn"（崩溃场景），其内存增量丢失—— 重启后新 turn
	 * 从零开始累计，已持久化的 sessionTotals 不受影响。
	 * </p>
	 * @param snapshot 持久化快照
	 * @return 重建后的 SessionUsage 实例
	 */
	public static SessionUsage reconstitute(UsageSnapshot snapshot) {
		if (snapshot == null) {
			return new SessionUsage(null);
		}
		SessionUsage usage = new SessionUsage(snapshot.sessionId());
		usage.sessionTotals = snapshot.sessionTotals() != null ? snapshot.sessionTotals() : UsageTotals.zero();
		if (snapshot.turns() != null) {
			for (UsageSnapshot.TurnUsageSnapshot turnSnap : snapshot.turns().values()) {
				TurnUsage turn = new TurnUsage(turnSnap.turnId());
				if (turnSnap.steps() != null) {
					for (UsageSnapshot.StepUsageSnapshot stepSnap : turnSnap.steps().values()) {
						StepUsage step = new StepUsage(stepSnap.stepId());
						step.restoreFrom(stepSnap.ownUsage());
						turn.addRestoredStep(step);
					}
				}
				if (turnSnap.finishedAt() != null) {
					turn.restoreFinishedAt(turnSnap.finishedAt());
				}
				usage.turns.put(turnSnap.turnId(), turn);
			}
		}
		return usage;
	}

	/**
	 * 事件处理入口（EventBus.SyncSubscriber 回调）。
	 * <p>
	 * 同步通知在 publish/publishBatch 调用栈内执行，保证事件发布后内存账本立即可见。
	 * </p>
	 * @param envelopes 本次发布的事件列表
	 */
	public void applyEvents(List<EventEnvelope> envelopes) {
		lock.lock();
		try {
			if (envelopes == null || envelopes.isEmpty()) {
				return;
			}
			for (EventEnvelope envelope : envelopes) {
				SessionEvent event = envelope.data();
				if (event instanceof StepEnded se) {
					onStepEnded(se);
				}
				else if (event instanceof TurnEnded te) {
					onTurnEnded(te);
				}
				else if (event instanceof TurnFailed tf) {
					onTurnFailed(tf);
				}
				// 其他事件忽略
			}
		}
		finally {
			lock.unlock();
		}
	}

	private void onStepEnded(StepEnded event) {
		TurnUsage turn = turns.computeIfAbsent(event.turnId(), TurnUsage::new);
		UsageTotals before = turn.turnTotals();
		turn.onStepEnded(event);
		UsageTotals after = turn.turnTotals();
		sessionTotals = sessionTotals.add(delta(before, after));
	}

	private void onTurnEnded(TurnEnded event) {
		TurnUsage turn = turns.get(event.turnId());
		if (turn != null) {
			turn.finalize(event.timestamp());
		}
	}

	private void onTurnFailed(TurnFailed event) {
		TurnUsage turn = turns.get(event.turnId());
		if (turn != null) {
			turn.finalize(event.timestamp());
		}
	}

	/** 计算 before/after 差额（用于增量累加 sessionTotals） */
	private static UsageTotals delta(UsageTotals before, UsageTotals after) {
		if (before == null) {
			return after;
		}
		return after.subtract(before);
	}

	/**
	 * 产出不可变快照（持久化 + API 响应通用）。
	 * <p>
	 * 含 session 级累计 + 所有 turn 明细（含 step 级 + subagent 下钻），可安全序列化到会话元信息或返回前端。
	 * </p>
	 * @return 当前账本的不可变快照
	 */
	public UsageSnapshot snapshot() {
		lock.lock();
		try {
			Map<TurnId, UsageSnapshot.TurnUsageSnapshot> turnSnaps = new LinkedHashMap<>();
			for (TurnUsage turn : turns.values()) {
				turnSnaps.put(turn.turnId(), snapshotTurn(turn));
			}
			return new UsageSnapshot(sessionId, sessionTotals, Map.copyOf(turnSnaps));
		}
		finally {
			lock.unlock();
		}
	}

	private static UsageSnapshot.TurnUsageSnapshot snapshotTurn(TurnUsage turn) {
		Map<StepId, UsageSnapshot.StepUsageSnapshot> stepSnaps = new LinkedHashMap<>();
		for (StepUsage step : turn.steps().values()) {
			stepSnaps.put(step.stepId(), new UsageSnapshot.StepUsageSnapshot(step.stepId(), step.ownUsage()));
		}
		return new UsageSnapshot.TurnUsageSnapshot(turn.turnId(), turn.turnTotals(), turn.finishedAt(),
				Map.copyOf(stepSnaps));
	}

	public SessionId sessionId() {
		return sessionId;
	}

	/** session 级累计用量（实时，含所有 turn 已发生的消耗）。 */
	public UsageTotals sessionTotals() {
		lock.lock();
		try {
			return sessionTotals;
		}
		finally {
			lock.unlock();
		}
	}

	/** 当前 turn 进行中的实时用量（用于前端实时显示）。 */
	public UsageTotals liveTurnTotals(TurnId turnId) {
		lock.lock();
		try {
			TurnUsage turn = turns.get(turnId);
			return turn == null ? UsageTotals.zero() : turn.turnTotals();
		}
		finally {
			lock.unlock();
		}
	}

}
