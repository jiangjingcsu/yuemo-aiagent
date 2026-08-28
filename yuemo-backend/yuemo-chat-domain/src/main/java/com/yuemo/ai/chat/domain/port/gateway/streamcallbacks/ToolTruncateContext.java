package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;

/**
 * 工具调用被 LLM 输出截断回调上下文 —— {@code StreamCallbacks#onToolTruncate} 的入参。
 * <p>
 * 当 LLM 输出因 finish_reason=length/pause_turn 被截断，导致 tool_call 的 arguments 不完整、
 * 从未实际执行时触发。承载被截断的工具调用信息与截断原因。
 * <p>
 * 不携带 stepId —— 由领域层 {@code currentStep} 维护，application 层经
 * {@code StreamCallbacks.currentStepId()} 查询，advisor 不感知。
 * </p>
 *
 * @param callId 被截断的 tool call ID，由 {@link ToolCallId} 保证非空
 * @param toolName 被截断的工具名，非空非 blank
 * @param arguments 被截断的原始 arguments，非空（通常是空串或不完整 JSON 片段）
 * @param finishReason 触发截断的原始 finish_reason（length/pause_turn 等），非空非 blank
 * @param reasonDesc 面向用户的中文描述，非空非 blank
 */
public record ToolTruncateContext(ToolCallId callId, String toolName, String arguments, String finishReason,
		String reasonDesc) {

	public ToolTruncateContext {
		Objects.requireNonNull(toolName, "toolName 不能为空");
		Objects.requireNonNull(arguments, "arguments 不能为空");
		Objects.requireNonNull(finishReason, "finishReason 不能为空");
		Objects.requireNonNull(reasonDesc, "reasonDesc 不能为空");
		if (toolName.isBlank()) {
			throw new IllegalArgumentException("toolName 不能为空白");
		}
		if (finishReason.isBlank()) {
			throw new IllegalArgumentException("finishReason 不能为空白");
		}
		if (reasonDesc.isBlank()) {
			throw new IllegalArgumentException("reasonDesc 不能为空白");
		}
		// arguments 允许空字符串（不完整 JSON 片段），但不允许 null
	}

}
