package com.yuemo.ai.chat.domain.model.session.usage;

import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;

/**
 * Step 用量账本实体 —— 一个 step 范围内的 LLM 调用 token 与费用记账。
 * <p>
 * 一个 step 对应 session 中一次 stepId 的生命周期。该 step 的总用量即 ownUsage（父 LLM 自己的调用消耗，由
 * {@link StepEnded} 累加）。
 * </p>
 * <p>
 * <b>subagent 计费</b>：subagent 执行归属子 session，子 session 有独立的 SessionUsage 记账， 父 step 不再聚合
 * subagentUsages。前端展示总 usage 时通过 childSessionId 关联查询子 session 的 usage 接口。
 * </p>
 * <p>
 * 可变实体，由 {@link SessionUsage} 在收到事件时同步累加，无需并发保护——SessionUsage 的同步订阅者 在 EventBus
 * 发布线程内串行调用。
 * </p>
 *
 * @param stepId step 的 ID
 */
public final class StepUsage {

	private final StepId stepId;

	/** LLM 自己的用量累计 */
	private UsageTotals ownUsage = UsageTotals.zero();

	public StepUsage(StepId stepId) {
		this.stepId = stepId;
	}

	/**
	 * 累加一次 step 用量。
	 * @param stepEnded StepEnded 事件
	 */
	public void accumulateOwn(StepEnded stepEnded) {
		if (stepEnded == null) {
			return;
		}
		ownUsage = ownUsage.add(UsageTotals.of(stepEnded.tokens(), stepEnded.cost()));
	}

	/**
	 * 该 step 的总用量 = ownUsage。
	 * @return step 全部用量
	 */
	public UsageTotals stepTotals() {
		return ownUsage;
	}

	/**
	 * 从快照恢复 step 账本状态（reconstitute 专用，包级可见）。
	 * <p>
	 * 仅 {@link SessionUsage#reconstitute(UsageSnapshot)} 调用，外部不应使用。 直接替换内部状态，不累加。
	 * </p>
	 * @param own LLM 自己的用量快照
	 */
	void restoreFrom(UsageTotals own) {
		this.ownUsage = own == null ? UsageTotals.zero() : own;
	}

	public StepId stepId() {
		return stepId;
	}

	public UsageTotals ownUsage() {
		return ownUsage;
	}

}
