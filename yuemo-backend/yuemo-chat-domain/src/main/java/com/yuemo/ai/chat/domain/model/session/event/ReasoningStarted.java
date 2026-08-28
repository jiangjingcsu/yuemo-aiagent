package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理流开始。
 * <p>
 * type: session.next.reasoning.started, durable: true
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param reasoningId 推理流 ID
 */
@SessionEventType(SessionEventTypes.REASONING_STARTED)
public record ReasoningStarted(SessionId sessionId, TurnId turnId, StepId stepId, ReasoningId reasoningId,
		Instant timestamp) implements SessionEvent {

	public ReasoningStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(reasoningId, "reasoningId");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
