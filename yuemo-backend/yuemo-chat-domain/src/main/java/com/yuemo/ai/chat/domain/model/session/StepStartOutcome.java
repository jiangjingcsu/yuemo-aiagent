package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.event.StepStarted;

/**
 * step 开启结果 —— {@link Turn#startStep} 的返回值。
 * <p>
 * 承载新 step 的 {@link StepStarted} 事件与本次 step 开启时触发的 turn 终结原因。 当达到 step 数上限时，仍会创建收尾 step（让
 * LLM 以 tool_choice=none 输出最终文本）， 但 {@code endReason} 被置为
 * {@link TurnEndReason#STEP_LIMIT_REACHED}，供上层 advisor 设置 tool_choice 并最终以该 reason 终结
 * turn。
 * </p>
 *
 * @param started {@link StepStarted} 事件（含分配的 stepId），非空
 * @param endReason step 开启时触发的 turn 终结原因；正常开启为 null，达到 step 上限时为
 * {@link TurnEndReason#STEP_LIMIT_REACHED}
 */
public record StepStartOutcome(StepStarted started, TurnEndReason endReason) {

	public StepStartOutcome {
		Objects.requireNonNull(started, "started 不能为空");
		// endReason 可空（正常开启）
	}

}
