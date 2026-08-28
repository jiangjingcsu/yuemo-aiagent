package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 对话消息角色枚举。
 *
 * <p>
 * 对齐 LLM 消息角色，用于 {@code ChatContextMessage} 的 role 字段， 消除字符串硬编码，编译期保证穷尽性。
 *
 * <ul>
 * <li>{@link #USER} - 用户输入消息</li>
 * <li>{@link #ASSISTANT} - AI 回复消息（含工具调用）</li>
 * <li>{@link #SYSTEM} - 系统提示消息</li>
 * <li>{@link #TOOL} - 工具响应消息</li>
 * <li>{@link #COMPACTION} - 上下文压缩摘要消息（下游转换器据此打标记 metadata）</li>
 * </ul>
 */
public enum ChatMessageRole {

	/** 用户输入消息 */
	USER("user", "用户输入"),

	/** AI 回复消息（含工具调用） */
	ASSISTANT("assistant", "AI 回复"),

	/** 系统提示消息 */
	SYSTEM("system", "系统提示"),

	/** 工具响应消息 */
	TOOL("tool", "工具响应"),

	/** 上下文压缩摘要消息（下游转换器据此打标记 metadata） */
	COMPACTION("compaction", "压缩摘要");

	private static final Map<String, ChatMessageRole> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(ChatMessageRole::code, Function.identity()));

	private final String code;

	private final String desc;

	ChatMessageRole(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/**
	 * 返回 code 值（JSON 序列化输出此值）
	 * @return code 字符串
	 */
	@JsonValue
	public String code() {
		return code;
	}

	/**
	 * 返回中文描述
	 * @return 描述文本
	 */
	public String desc() {
		return desc;
	}

	/**
	 * 根据 code 字符串反查枚举常量
	 * @param code code 字符串
	 * @return 对应枚举常量
	 * @throws IllegalArgumentException 未知 code 时抛出
	 */
	@JsonCreator
	public static ChatMessageRole fromCode(String code) {
		ChatMessageRole role = CODE_MAP.get(code);
		if (role == null) {
			throw new IllegalArgumentException("未知的ChatMessageRole编码: " + code);
		}
		return role;
	}

}
