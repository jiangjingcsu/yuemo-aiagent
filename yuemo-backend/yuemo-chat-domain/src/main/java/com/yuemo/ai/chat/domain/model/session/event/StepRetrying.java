package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：Step 自动重试中（step 级，live-only）。
 * <p>
 * type: session.next.step.retrying, durable: false（仅 SSE 推送，不持久化）
 * </p>
 * <p>
 * LLM 流式响应失败后，advisor 在触发自动重试前推送本事件。前端收到后：
 * </p>
 * <ul>
 * <li>清空当前 step 已累积的 text/reasoning chunk（避免重试后内容重复）</li>
 * <li>显示"正在重试（第 {@code attempt} 次）"状态</li>
 * </ul>
 *
 * @param turnId 该 Step 所属 turn 的唯一标识
 * @param stepId 该 Step 的标识（用于路由 step 内的 Text/Tool/Reasoning 事件）
 * @param attempt 重试次数（1=首次重试，2=第二次重试，...）
 * @param error 触发重试的错误信息（已分类，retryable=true）
 */
@SessionEventType(value = SessionEventTypes.STEP_RETRYING, durable = false)
public record StepRetrying(SessionId sessionId, TurnId turnId, StepId stepId, int attempt, ErrorInfo error,
		Instant timestamp) implements SessionEvent {

	public StepRetrying {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireMin(attempt, 1, "attempt");
		EventValidations.requireNonNull(error, "error");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
