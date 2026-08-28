package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.TurnEndReason;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;

/**
 * step 开启回调返回值 —— {@code StreamCallbacks#onStepStart} 的返回值。
 * <p>
 * 承载 stepId 与 step 开启时触发的 turn 终结原因。 advisor 据此判断是否设置 {@code tool_choice=none}（endReason
 * 为 {@link TurnEndReason#STEP_LIMIT_REACHED} 时）， 让 LLM 停止工具调用、输出最终文本。
 * </p>
 * <p>
 * 与各回调 Context 类同包统一管理：后期若其他回调方法需要返回值包装类，统一在本包创建， 保持"统一流程、统一包"的结构约定。
 * </p>
 *
 * @param stepId 新 step 的标识，非空
 * @param endReason step 开启时触发的 turn 终结原因；正常开启为 null，达到 step 上限时为
 * {@link TurnEndReason#STEP_LIMIT_REACHED}
 */
public record StepStartResult(StepId stepId, TurnEndReason endReason) {

	public StepStartResult {
		Objects.requireNonNull(stepId, "stepId 不能为空");
		// endReason 可空（正常开启）
	}

}
