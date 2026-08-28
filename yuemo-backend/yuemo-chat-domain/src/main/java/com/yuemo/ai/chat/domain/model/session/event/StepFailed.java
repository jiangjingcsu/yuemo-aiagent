package com.yuemo.ai.chat.domain.model.session.event;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：推理 Step 失败（step 级错误，与 {@link StepEnded} 互斥）。
 * <p>
 * type: session.next.step.failed, durable: true
 * </p>
 * <p>
 * turn=message 模型：StepFailed 标记 turn 内某个 step 失败，投影器据此把 error 累积到 turn builder。turn 的
 * finalize 由随后的 TurnFailed 驱动（chatStream complete 时根据 turn 内是否有 StepFailed 决定推 TurnEnded
 * 还是 TurnFailed）。
 * </p>
 * <p>
 * 推送路径：LLM 流式响应失败由 SessionEventStreamAdvisor.doOnError 推送；初始化失败（advisor 链未启动）时由
 * YuemoSessionEventGatewayAdapter 兜底推送。工具执行失败不推本事件--已由 ToolCallingManager 转为错误字符串回传
 * LLM，走正常 StepEnded 路径。
 * </p>
 *
 * @param turnId 该 Step 所属 turn 的唯一标识
 * @param stepId 该 Step 的标识
 * @param error 失败错误信息
 */
@SessionEventType(SessionEventTypes.STEP_FAILED)
public record StepFailed(SessionId sessionId, TurnId turnId, StepId stepId, ErrorInfo error,
		Instant timestamp) implements SessionEvent {

	public StepFailed {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(error, "error");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
