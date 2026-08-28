package com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * ExitPlanMode 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link ExitPlanModeToolPolicy#decide} 在领域校验通过后返回，{@code ExitPlanModeToolExecutor} 通过
 * {@code switch} 穷尽匹配 {@link ExitPlan} 子类型，执行用户询问、PermissionMode 恢复与 plan 文件写入。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：ExitPlanMode 决策类型固定单一（退出 plan 模式），sealed 带来编译期穷尽检查。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link ExitPlan} 携带 LLM 传入的 {@code plan}（计划内容）与 {@code planFile}（文件名），
 * 供执行器写入文件使用，无需回溯 {@link com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest}。
 * </p>
 */
public sealed interface ExitPlanModeDecision extends Decision permits ExitPlanModeDecision.ExitPlan {

	/**
	 * 退出 plan 模式决策。
	 *
	 * @param plan 计划内容（完整的 markdown 计划文本）
	 * @param planFile LLM 显式传入的计划文件名（可 null/空，执行器自动生成文件名）
	 */
	record ExitPlan(String plan, String planFile) implements ExitPlanModeDecision {

	}

}
