package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：文本流开始。
 * <p>
 * type: session.next.text.started, durable: true
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param textId 文本流 ID
 */
@SessionEventType(SessionEventTypes.TEXT_STARTED)
public record TextStarted(SessionId sessionId, TurnId turnId, StepId stepId, TextId textId,
		Instant timestamp) implements SessionEvent {

	public TextStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(textId, "textId");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
