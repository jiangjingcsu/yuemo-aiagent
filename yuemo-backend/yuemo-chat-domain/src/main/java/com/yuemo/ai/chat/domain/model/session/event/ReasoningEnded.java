package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理流结束，携带完整推理文本。
 * <p>
 * type: session.next.reasoning.ended, durable: true
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param reasoningId 推理流 ID
 * @param reasoningKey 从 metadata 解析推理内容时命中的 key（非 null；回传给 LLM 时用
 * {@code ReasoningKeys.toWireKey} 映射 wire 字段名）。老数据重放时可能为 null，由消费方兜底为默认 key
 * @param text 完整推理文本
 */
@SessionEventType(SessionEventTypes.REASONING_ENDED)
public record ReasoningEnded(SessionId sessionId, TurnId turnId, StepId stepId, ReasoningId reasoningId,
		String reasoningKey, String text, Instant timestamp) implements SessionEvent {

	public ReasoningEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(reasoningId, "reasoningId");
		// reasoningKey 可空（老数据重放场景），text 不允许 null
		EventValidations.requireNonNull(text, "text");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
