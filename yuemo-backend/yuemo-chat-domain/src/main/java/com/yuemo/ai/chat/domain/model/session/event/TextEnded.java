package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：文本流结束，携带完整文本。
 * <p>
 * type: session.next.text.ended, durable: true
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param textId 文本流 ID
 * @param text 完整文本
 */
@SessionEventType(SessionEventTypes.TEXT_ENDED)
public record TextEnded(SessionId sessionId, TurnId turnId, StepId stepId, TextId textId, String text,
		Instant timestamp) implements SessionEvent {

	public TextEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(textId, "textId");
		// text 允许空字符串，但不允许 null
		EventValidations.requireNonNull(text, "text");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
