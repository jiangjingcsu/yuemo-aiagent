package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * 工作流运行结果（引擎输出）。
 *
 * @param status 终态（COMPLETED / FAILED / KILLED）
 * @param returnValue 脚本顶层 return 的值（COMPLETED 且非 null 时）
 * @param error 失败原因（FAILED 时）
 */
public record WorkflowRunResult(WorkflowRunStatus status, Object returnValue, String error) {

	public static WorkflowRunResult completed(Object returnValue) {
		return new WorkflowRunResult(WorkflowRunStatus.COMPLETED, returnValue, null);
	}

	public static WorkflowRunResult failed(String error) {
		return new WorkflowRunResult(WorkflowRunStatus.FAILED, null, error);
	}

	public static WorkflowRunResult killed() {
		return new WorkflowRunResult(WorkflowRunStatus.KILLED, null, null);
	}

}