package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：文本流增量（live delta，不持久化）。
 * <p>
 * type: session.next.text.delta, durable: false（live-only）
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param textId 文本流 ID
 * @param delta 增量文本
 */
@SessionEventType(value = SessionEventTypes.TEXT_DELTA, durable = false)
public record TextDelta(SessionId sessionId, TurnId turnId, StepId stepId, TextId textId, String delta,
		Instant timestamp) implements SessionEvent {

	public TextDelta {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(textId, "textId");
		// delta 允许空字符串（LLM 偶发空 chunk），但不允许 null
		EventValidations.requireNonNull(delta, "delta");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
