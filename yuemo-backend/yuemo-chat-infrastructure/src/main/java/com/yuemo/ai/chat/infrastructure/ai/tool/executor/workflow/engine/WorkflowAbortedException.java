package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

/**
 * 工作流被取消（kill / abort）异常。
 * <p>
 * 脚本侧以 {@code WorkflowAbortedError} 语义传播：hook 层捕获后结束运行并标记 killed（而非 failed）。
 * </p>
 */
public class WorkflowAbortedException extends RuntimeException {

	public WorkflowAbortedException() {
		super("workflow 已被取消");
	}

}