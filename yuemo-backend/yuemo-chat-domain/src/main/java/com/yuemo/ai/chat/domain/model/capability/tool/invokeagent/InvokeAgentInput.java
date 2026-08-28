package com.yuemo.ai.chat.domain.model.capability.tool.invokeagent;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * InvokeAgent 工具输入参数（对齐 Claude Code Agent 工具协议）。
 * <p>
 * 主 LLM 通过 function calling 调用 Agent 工具，将任务委派给指定子 Agent。子 Agent 在独立子 session 中执行任务， 结果作为
 * tool_result 回喂主 LLM。
 * </p>
 *
 * @param subagent_type 子 Agent 类型（可空，省略时由 Policy 回退到 "general"）
 * @param description 任务简短描述（3-5 词，供主 LLM 理解意图，当前仅用于日志）
 * @param prompt 传给子 Agent 的具体指令（作为子会话的用户输入，不能为空）
 */
public record InvokeAgentInput(String subagent_type, String description, String prompt) implements ToolInput {

	/**
	 * Compact 构造器：校验 prompt 非空。
	 * <p>
	 * prompt 是子 Agent 的唯一 user message，空 prompt 会导致子 Agent 无任务可执行。
	 * </p>
	 * @throws IllegalArgumentException prompt 为 null 或空白时抛出
	 */
	public InvokeAgentInput {
		if (prompt == null || prompt.isBlank()) {
			throw new IllegalArgumentException("prompt 不能为空");
		}
	}

}
