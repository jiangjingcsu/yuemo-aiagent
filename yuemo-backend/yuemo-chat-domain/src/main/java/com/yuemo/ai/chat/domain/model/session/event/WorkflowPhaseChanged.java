package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 工作流阶段切换事件（live-only，仅 SSE 推送）。
 * <p>
 * 引擎在 phase started/done 时发布，前端据此展示阶段进度（running → done）。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param runId 工作流运行 ID
 * @param phase 阶段名
 * @param done 是否已结束（false = started，true = done）
 * @param timestamp 事件时间
 */
@SessionEventType(value = SessionEventTypes.WORKFLOW_PHASE_CHANGED, durable = false)
public record WorkflowPhaseChanged(SessionId sessionId, String runId, String phase, boolean done,
		Instant timestamp) implements SessionEvent {

	public WorkflowPhaseChanged {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(runId, "runId");
		EventValidations.requireNonNull(phase, "phase");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

}