package com.yuemo.ai.chat.domain.model.capability.tool.invokeagent;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * InvokeAgent 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link InvokeAgentToolPolicy#decide} 在领域校验通过后返回，{@code InvokeAgentToolExecutor} 通过
 * {@code switch} 穷尽匹配决策类型，执行子 Agent 调度。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：当前仅 {@link InvokeSubagent} 一个子类型。新增决策类型（如未来支持异步调度）需修改本接口的 permits
 * 列表，sealed 带来的编译期穷尽检查收益大于开闭原则的让步。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link InvokeSubagent} 携带 executor 调用 {@code callbacks.onInvokeSubagent}
 * 所需的领域参数
 * （subagentType/prompt/depth）。parentSessionId/parentTurnId/rootTurnId/parentStepId 等领域 ID
 * 不再透传到 decision，由 application 层 {@code OrchestratorStreamCallbacks.onInvokeSubagent}
 * 实现内聚 Session 聚合根自查。 {@code permissionMode} 属于运行时动态状态（由 advisor 实时更新 holder），不放入 domain
 * Decision，由 executor 从 {@code ToolExecutionContext} 实时读取。
 * </p>
 */
public sealed interface InvokeAgentDecision extends Decision permits InvokeAgentDecision.InvokeSubagent {

	/**
	 * 调用子 Agent 决策。
	 *
	 * @param subagentType 子 Agent 类型名（已处理 null/空白回退到 "general"）
	 * @param description 任务简短描述（仅用于日志）
	 * @param prompt 传给子 Agent 的具体指令
	 * @param depth 子 Agent 递归深度（主会话调用时为 1，每嵌套一层 +1；与 ToolCallRequest.subagentDepth
	 * 不同，后者是父 Agent 的深度）
	 */
	record InvokeSubagent(String subagentType, String description, String prompt,
			int depth) implements InvokeAgentDecision {
	}

}
