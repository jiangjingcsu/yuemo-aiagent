package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * 工作流脚本解析异常（脚本结构/语法层面的可预期错误）。
 * <p>
 * 消息面向调用方（LLM/工具执行器），应携带可执行的修正指引，而不是笼统的语法错误。 抛出处：{@link WorkflowScriptParser}。
 * </p>
 */
public class WorkflowScriptParseException extends RuntimeException {

	public WorkflowScriptParseException(String message) {
		super(message);
	}

}