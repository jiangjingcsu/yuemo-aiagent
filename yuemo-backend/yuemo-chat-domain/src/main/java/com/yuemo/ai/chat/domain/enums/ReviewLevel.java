package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 代码审查努力级别枚举。
 * <p>
 * 对齐 Claude Code ReportFindings 协议中的 level 字段，表示审查投入的深度。 级别从高到低：{@link #CRITICAL} &gt;
 * {@link #HIGH} &gt; {@link #MEDIUM} &gt; {@link #LOW}。
 * </p>
 */
public enum ReviewLevel {

	CRITICAL("critical", "关键"), HIGH("high", "高"), MEDIUM("medium", "中"), LOW("low", "低");

	private static final Map<String, ReviewLevel> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(ReviewLevel::code, Function.identity()));

	private final String code;

	private final String desc;

	ReviewLevel(String code, String desc) {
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
	public static ReviewLevel fromCode(String code) {
		ReviewLevel level = CODE_MAP.get(code);
		if (level == null) {
			throw new IllegalArgumentException("未知的 ReviewLevel 编码: " + code);
		}
		return level;
	}

}
