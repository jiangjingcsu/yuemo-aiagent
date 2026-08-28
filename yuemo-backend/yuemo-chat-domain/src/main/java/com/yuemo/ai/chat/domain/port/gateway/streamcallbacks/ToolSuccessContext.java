package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;

/**
 * 工具调用成功回调上下文 —— {@code StreamCallbacks#onToolSuccess} 的入参。
 * <p>
 * 承载工具调用成功时的调用 ID、工具名、执行结果、提供商标识。
 * <p>
 * 不携带 stepId —— 由领域层 {@code currentStep} 维护，application 层经
 * {@code StreamCallbacks.currentStepId()} 查询，advisor 不感知。
 * </p>
 *
 * @param callId 工具调用 ID，由 {@link ToolCallId} 保证非空
 * @param tool 工具名称，非空非 blank
 * @param result 工具执行结果，非空
 * @param provider 提供商标识，可 null
 */
public record ToolSuccessContext(ToolCallId callId, String tool, ToolResult result, String provider) {

	public ToolSuccessContext {
		Objects.requireNonNull(tool, "tool 不能为空");
		Objects.requireNonNull(result, "result 不能为空");
		// provider 可空
		if (tool.isBlank()) {
			throw new IllegalArgumentException("tool 不能为空白");
		}
	}

}
