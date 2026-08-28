package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：prompt 通过校验被接受入队。
 * <p>
 * type: session.next.prompt.admitted, durable: true
 * </p>
 * <p>
 * 对齐 opencode 真两段式：admit 同步段仅产出本事件（分配 promptMessageId + 校验通过）， 不携带投递模式--投递语义已移除。
 * </p>
 *
 * @param promptMessageId 用户消息 ID（"msg_" 前缀）
 * @param prompt 接受的 prompt 文本
 */
@SessionEventType(SessionEventTypes.PROMPT_ADMITTED)
public record PromptAdmitted(SessionId sessionId, PromptMessageId promptMessageId, String prompt,
		Instant timestamp) implements SessionEvent {

	public PromptAdmitted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(promptMessageId, "promptMessageId");
		EventValidations.requireNonBlank(prompt, "prompt");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
