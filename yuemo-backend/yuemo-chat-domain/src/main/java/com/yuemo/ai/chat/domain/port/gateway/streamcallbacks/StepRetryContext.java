package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * step 重试回调上下文 —— {@code StreamCallbacks#onStepRetry} 的入参。
 * <p>
 * 承载重试次数与触发重试的错误信息。 由 {@code LlmRetryStreamAdvisor} 在可重试错误触发重新订阅前调用， application 层
 * {@code OrchestratorStreamCallbacks} 据此调 {@code Session.startStepRetry} 产出
 * {@code StepRetrying} 事件（让前端清空已显示 chunk + 显示重试中状态）。
 * <p>
 * 不携带 stepId —— stepId 由领域层 {@code currentStep} 维护，application 层经
 * {@code StreamCallbacks.currentStepId()} 查询，advisor 不感知。
 * </p>
 *
 * @param attempt 重试次数（从 1 开始递增），必须 &gt;= 1
 * @param error 触发重试的错误信息，非空
 */
public record StepRetryContext(int attempt, ErrorInfo error) {

	public StepRetryContext {
		Objects.requireNonNull(error, "error 不能为空");
		if (attempt < 1) {
			throw new IllegalArgumentException("attempt 必须 >= 1, 实际: " + attempt);
		}
	}

}
