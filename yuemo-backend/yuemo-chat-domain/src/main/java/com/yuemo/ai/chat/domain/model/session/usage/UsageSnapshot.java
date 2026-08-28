package com.yuemo.ai.chat.domain.model.session.usage;

import java.time.Instant;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * SessionUsage 完整快照值对象（不可变，用于持久化与 API 响应）。
 * <p>
 * 由 {@link SessionUsage#snapshot()} 在 turn 结束时产出，写入会话元信息的 {@code usage} 节点， 或经 HTTP API
 * 返回前端。重启时由会话元信息反序列化此快照重建 {@link SessionUsage} 内存态。
 * </p>
 * <p>
 * 三层嵌套结构对应用量账本的三层领域模型：
 * </p>
 * <ul>
 * <li>{@link UsageSnapshot} —— session 维度（所有 turn 累计）</li>
 * <li>{@link TurnUsageSnapshot} —— turn 维度（含 step 明细可下钻）</li>
 * <li>{@link StepUsageSnapshot} —— step 维度（含 ownUsage）</li>
 * </ul>
 *
 * @param sessionId 会话 ID
 * @param sessionTotals session 级累计用量
 * @param turns 所有 turn 的账本快照，key=turnId
 */
public record UsageSnapshot(SessionId sessionId, UsageTotals sessionTotals, Map<TurnId, TurnUsageSnapshot> turns) {

	/**
	 * Turn 维度用量快照。
	 *
	 * @param turnId turn 唯一标识
	 * @param turnTotals turn 级总用量（所有 step 累计）
	 * @param finishedAt turn 完成时间戳，null 表示 turn 进行中
	 * @param steps 该 turn 内所有 step 的账本快照，key=stepId
	 */
	public record TurnUsageSnapshot(TurnId turnId, UsageTotals turnTotals, Instant finishedAt,
			Map<StepId, StepUsageSnapshot> steps) {
	}

	/**
	 * Step 维度用量快照。
	 * <p>
	 * 一个 step 的总用量 = {@link #ownUsage}。
	 * </p>
	 *
	 * @param stepId step 的 ID
	 * @param ownUsage LLM 自己的调用用量
	 */
	public record StepUsageSnapshot(StepId stepId, UsageTotals ownUsage) {
	}

}
