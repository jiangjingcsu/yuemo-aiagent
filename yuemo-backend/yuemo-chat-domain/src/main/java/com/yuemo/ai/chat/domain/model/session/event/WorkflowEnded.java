package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 工作流终结事件（live-only，仅 SSE 推送）。
 * <p>
 * 后台 run 完成/失败/取消时发布，携带终态与返回值/错误，前端据此收尾展示并触发通知。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param runId 工作流运行 ID
 * @param status 终态（completed / failed / killed）
 * @param returnValue 脚本顶层 return 值（completed 时）
 * @param error 失败原因（failed 时）
 * @param timestamp 事件时间
 */
@SessionEventType(value = SessionEventTypes.WORKFLOW_ENDED, durable = false)
public record WorkflowEnded(SessionId sessionId, String runId, String status, Object returnValue, String error,
		Instant timestamp) implements SessionEvent {

	public WorkflowEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(runId, "runId");
		EventValidations.requireNonNull(status, "status");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

}