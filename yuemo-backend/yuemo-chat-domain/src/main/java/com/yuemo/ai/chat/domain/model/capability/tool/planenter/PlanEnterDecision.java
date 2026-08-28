package com.yuemo.ai.chat.domain.model.capability.tool.planenter;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * PlanEnter 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link PlanEnterToolPolicy#decide} 在领域校验通过后返回，{@code PlanEnterToolExecutor} 通过
 * {@code switch} 穷尽匹配 {@link EnterPlan} 子类型，执行用户询问与 Agent 切换。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：PlanEnter 决策类型固定单一（进入 plan 模式），sealed 带来编译期穷尽检查。
 * </p>
 *
 * <p>
 * <b>无字段 Decision</b>：PlanEnter 执行所需状态（sessionId/workspace/toolUseId）全部从
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest} 获取，Decision
 * 仅作为「允许执行」的信号。
 * </p>
 */
public sealed interface PlanEnterDecision extends Decision permits PlanEnterDecision.EnterPlan {

	/**
	 * 进入 plan 模式决策（无字段，仅作允许执行信号）。
	 */
	record EnterPlan() implements PlanEnterDecision {

	}

}
