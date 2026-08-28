package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 工作流启动事件（live-only，仅 SSE 推送）。
 * <p>
 * 后台 workflow run 开始时发布，前端据此在时间线展示工作流卡片并开始接收进度。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param runId 工作流运行 ID
 * @param workflowName 工作流名称（meta.name 或 fallback）
 * @param timestamp 事件时间
 */
@SessionEventType(value = SessionEventTypes.WORKFLOW_STARTED, durable = false)
public record WorkflowStarted(SessionId sessionId, String runId, String workflowName,
		Instant timestamp) implements SessionEvent {

	public WorkflowStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(runId, "runId");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

}