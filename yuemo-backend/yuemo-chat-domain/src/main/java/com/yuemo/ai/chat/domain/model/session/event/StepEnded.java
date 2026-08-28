package com.yuemo.ai.chat.domain.model.session.event;

import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;

import java.time.Instant;
import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理 Step 结束。
 * <p>
 * type: session.next.step.ended, durable: true
 * </p>
 * <p>
 * turn=message 模型：StepEnded 不再 finalize 一条 AssistantMessage，而是把 cost/tokens 累积到 turn
 * builder。 turn 的 finalize 由 TurnEnded/TurnFailed 驱动。
 * </p>
 *
 * @param turnId 该 Step 所属 turn 的唯一标识
 * @param stepId 该 Step 的标识
 * @param finish 结束原因
 * @param cost 费用，可 null
 * @param tokens Token 用量，可 null
 * @param files 本 Step 触及的文件列表，可 null
 */
@SessionEventType(SessionEventTypes.STEP_ENDED)
public record StepEnded(SessionId sessionId, TurnId turnId, StepId stepId, FinishReason finish, Cost cost,
		TokenUsage tokens, List<String> files, Instant timestamp) implements SessionEvent {

	public StepEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(finish, "finish");
		// cost/tokens 按 Javadoc 允许 null
		files = EventValidations.nullableListToEmpty(files);
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
