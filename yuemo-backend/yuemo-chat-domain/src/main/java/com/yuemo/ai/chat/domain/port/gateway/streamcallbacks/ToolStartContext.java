package com.yuemo.ai.chat.domain.port.gateway.streamcallbacks;

import java.util.Map;
import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;

/**
 * 工具调用开始回调上下文 —— {@code StreamCallbacks#onToolStart} 的入参。
 * <p>
 * 承载工具调用开始时的调用 ID、工具名、入参、提供商标识。
 * <p>
 * 不携带 stepId/turnId —— 由领域层 {@code currentStep}/{@code currentTurn} 维护，application 层经
 * {@code StreamCallbacks} 查询，advisor 不感知。
 * </p>
 *
 * @param callId 工具调用 ID（LLM tool_call.id 原值），由 {@link ToolCallId} 保证非空
 * @param tool 工具名称，非空非 blank
 * @param input 解析后的工具入参 Map，非空（空 Map 表示无入参）
 * @param provider 提供商标识，可 null
 */
public record ToolStartContext(ToolCallId callId, String tool, Map<String, Object> input, String provider) {

	public ToolStartContext {
		Objects.requireNonNull(tool, "tool 不能为空");
		Objects.requireNonNull(input, "input 不能为空");
		// provider 可空
		if (tool.isBlank()) {
			throw new IllegalArgumentException("tool 不能为空白");
		}
		// 防御性不可变拷贝
		input = Map.copyOf(input);
	}

}
