package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理流增量（live delta，不持久化）。
 * <p>
 * type: session.next.reasoning.delta, durable: false（live-only）
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param reasoningId 推理流 ID
 * @param delta 增量文本
 */
@SessionEventType(value = SessionEventTypes.REASONING_DELTA, durable = false)
public record ReasoningDelta(SessionId sessionId, TurnId turnId, StepId stepId, ReasoningId reasoningId, String delta,
		Instant timestamp) implements SessionEvent {

	public ReasoningDelta {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(reasoningId, "reasoningId");
		EventValidations.requireNonNull(delta, "delta");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
