package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * step 失败回调上下文 —— {@code StreamCallbacks#onStepFail} 的入参。
 * <p>
 * 承载失败 step 的错误信息。
 * <p>
 * 不携带 stepId —— stepId 由领域层 {@code currentStep} 维护，application 层经
 * {@code StreamCallbacks.currentStepId()} 查询，advisor 不感知。
 * </p>
 *
 * @param error 错误信息，非空
 */
public record StepFailContext(ErrorInfo error) {

	public StepFailContext {
		Objects.requireNonNull(error, "error 不能为空");
	}

}
