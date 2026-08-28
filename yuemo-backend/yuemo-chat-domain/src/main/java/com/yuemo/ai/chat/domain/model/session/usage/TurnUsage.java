package com.yuemo.ai.chat.domain.model.session.usage;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * Turn 用量账本实体 —— 一次 turn（一次用户输入 + 一次 AI 回复）范围内的全部 LLM 调用记账。
 * <p>
 * turn=message 模型：一个 turn 对应一条 AssistantMessage，内部可能含多个 step（多轮工具调用）。 每个 step 的用量由
 * {@link StepUsage} 承载，turn 级总量为所有 step 的 {@link StepUsage#stepTotals()} 之和。
 * </p>
 * <p>
 * 持久化时整体写入会话元信息的 {@code usage.turns[turnId]} 节点，前端可按 turn 维度回溯消耗明细。
 * </p>
 *
 * @param turnId turn 唯一标识
 */
public final class TurnUsage {

	private final TurnId turnId;

	/** 该 turn 内所有 step 的账本，key=stepId */
	private final Map<StepId, StepUsage> steps = new LinkedHashMap<>();

	/** turn 完成时间戳，null 表示 turn 进行中 */
	private Instant finishedAt;

	public TurnUsage(TurnId turnId) {
		this.turnId = turnId;
	}

	/**
	 * 处理 StepEnded 事件：累加到对应 step 的 ownUsage。
	 * @param event StepEnded
	 */
	public void onStepEnded(StepEnded event) {
		if (event == null) {
			return;
		}
		StepUsage step = steps.computeIfAbsent(event.stepId(), StepUsage::new);
		step.accumulateOwn(event);
	}

	/**
	 * 标记 turn 完成（由 TurnEnded 事件触发）。
	 * @param timestamp turn 完成时间
	 */
	public void finalize(Instant timestamp) {
		this.finishedAt = timestamp;
	}

	/**
	 * turn 级总用量 = 所有 step 的 stepTotals 之和。
	 * <p>
	 * 包含本 turn 内所有 LLM 调用。每次调用实时计算。
	 * </p>
	 * @return turn 全部用量的汇总
	 */
	public UsageTotals turnTotals() {
		UsageTotals totals = UsageTotals.zero();
		for (StepUsage step : steps.values()) {
			totals = totals.add(step.stepTotals());
		}
		return totals;
	}

	/**
	 * 收纳一个已构造的 step（reconstitute 专用，包级可见）。
	 * <p>
	 * 仅 {@link SessionUsage#reconstitute(UsageSnapshot)} 调用，外部不应使用。
	 * </p>
	 * @param step 已构造并填充好 ownUsage 的 StepUsage 实例
	 */
	void addRestoredStep(StepUsage step) {
		steps.put(step.stepId(), step);
	}

	/**
	 * 标记 turn 完成（reconstitute 专用，包级可见）。
	 * @param timestamp turn 完成时间
	 */
	void restoreFinishedAt(Instant timestamp) {
		this.finishedAt = timestamp;
	}

	public TurnId turnId() {
		return turnId;
	}

	public Instant finishedAt() {
		return finishedAt;
	}

	/** step 账本快照（不可变副本）。 */
	public Map<StepId, StepUsage> steps() {
		return Map.copyOf(steps);
	}

	/** turn 是否已完成。 */
	public boolean isFinished() {
		return finishedAt != null;
	}

}
