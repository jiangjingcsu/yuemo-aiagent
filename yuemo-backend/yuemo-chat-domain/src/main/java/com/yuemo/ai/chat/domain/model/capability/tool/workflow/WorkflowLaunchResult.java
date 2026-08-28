package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

/**
 * 工作流启动结果。
 *
 * @param runId 运行 ID（供 kill/查询/前端定位）
 */
public record WorkflowLaunchResult(String runId) {

}