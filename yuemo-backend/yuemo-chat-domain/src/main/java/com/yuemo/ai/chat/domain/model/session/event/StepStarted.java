package com.yuemo.ai.chat.domain.model.session.event;

import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理 Step 开始。
 * <p>
 * type: session.next.step.started, durable: true
 * </p>
 * <p>
 * turn=message 模型：一个 turn 含多个 step，step 事件携带 turnId 归属到对应 turn。 stepId 是 step 级标识， 用于把
 * TextDelta/ToolStarted 等事件路由到 turn builder 内正确的 content 块。
 * </p>
 *
 * @param turnId 该 Step 所属 turn 的唯一标识
 * @param stepId 该 Step 的标识（用于路由 step 内的 Text/Tool/Reasoning 事件）
 * @param agent 当前 Agent 标识
 * @param model 使用的模型选择器
 */
@SessionEventType(SessionEventTypes.STEP_STARTED)
public record StepStarted(SessionId sessionId, TurnId turnId, StepId stepId, String agent, ModelSelector model,
		Instant timestamp) implements SessionEvent {

	public StepStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		// agent/model 按 Javadoc 允许 null（与 TurnStarted 一致）
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
