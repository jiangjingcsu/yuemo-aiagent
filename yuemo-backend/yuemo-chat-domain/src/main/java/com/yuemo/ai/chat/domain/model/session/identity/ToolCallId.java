package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 工具调用 ID 值对象 —— 包装 LLM 返回的 tool_call.id。
 * <p>
 * 与其他 {@link Identifier} 子类不同，本类<b>不做前缀校验</b>——其值来自 LLM 返回的 tool_call.id，格式不可控（不同模型前缀不同，如
 * OpenAI 用 "call_"、Anthropic 用 "toolu_"）， 仅校验非空。因此不注册到 {@link IdPrefixRegistry}，不使用
 * {@link IdDefinition}。
 * </p>
 * <p>
 * 统一为小驼峰命名（{@code callId}），修复原 ToolStarted/ToolSuccess/ToolFailed 的 {@code callID}、
 * ToolTruncated 的 {@code callId}、PermissionAsked 的 {@code toolCallId} 三种命名不一致问题。
 * </p>
 *
 * @param value ID 字符串，来自 LLM 返回的 tool_call.id（格式不可控）
 */
public record ToolCallId(@JsonValue String value) implements Identifier {

	/** 紧凑构造器：仅校验非空（LLM 格式不可控，不做前缀校验） */
	public ToolCallId {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("工具调用 ID 不能为空");
		}
	}

	/** 从字符串构造工具调用 ID（用于反序列化） */
	@JsonCreator
	public static ToolCallId of(String value) {
		return new ToolCallId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
