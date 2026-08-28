package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * 工作流运行状态（对齐 Claude Code 的 {@code RunProgress.status}）。
 */
public enum WorkflowRunStatus {

	/** 正在后台运行 */
	RUNNING,
	/** 正常完成（含 returnValue） */
	COMPLETED,
	/** 脚本内抛错或引擎错误 */
	FAILED,
	/** 被 kill / 取消 */
	KILLED

}