package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

/**
 * 工作流执行错误（脚本侧可预期错误，结束运行标记 failed）。
 * <p>
 * 对齐 Claude Code 的 {@code WorkflowError}；{@code WorkflowAbortedException} 表示取消（killed）。
 * </p>
 */
public class WorkflowException extends RuntimeException {

	public WorkflowException(String message) {
		super(message);
	}

	public WorkflowException(String message, Throwable cause) {
		super(message, cause);
	}

}