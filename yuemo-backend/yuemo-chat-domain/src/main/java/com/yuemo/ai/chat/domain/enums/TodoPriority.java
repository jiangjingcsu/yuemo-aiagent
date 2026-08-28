package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Todo 任务优先级枚举。
 * <p>
 * 对标 inputschema.json 中 {@code "enum": ["high", "medium", "low"]} 的约束， 将原
 * {@code TodoItem.priority} 的 String 类型升级为类型安全的枚举，禁止任意字符串（如 "urgent"、"P0"）。
 * </p>
 * <p>
 * priority 为可选字段，{@code null} 表示未设置优先级，故枚举本身不含 NULL 成员， 由调用方用 null 表达"未设置"语义。
 * </p>
 */
public enum TodoPriority {

	HIGH("high", "高"), MEDIUM("medium", "中"), LOW("low", "低");

	private static final Map<String, TodoPriority> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(TodoPriority::code, Function.identity()));

	private final String code;

	private final String desc;

	TodoPriority(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	@JsonCreator
	public static TodoPriority fromCode(String code) {
		TodoPriority priority = CODE_MAP.get(code);
		if (priority == null) {
			throw new IllegalArgumentException("未知的 TodoPriority 编码: " + code);
		}
		return priority;
	}

}
