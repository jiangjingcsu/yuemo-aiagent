package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 压缩原因枚举
 *
 * <p>
 * 上下文压缩触发的原因。
 *
 * <ul>
 * <li>{@link #AUTO} - 自动触发（token 数超出上下文窗口）</li>
 * <li>{@link #MANUAL} - 手动触发（用户主动请求压缩）</li>
 * </ul>
 */
public enum CompactionReason {

	/** 自动触发（token 数超出上下文窗口） */
	AUTO("auto", "自动触发"),

	/** 手动触发（用户主动请求压缩） */
	MANUAL("manual", "手动触发");

	private static final Map<String, CompactionReason> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(CompactionReason::code, Function.identity()));

	private final String code;

	private final String desc;

	CompactionReason(String code, String desc) {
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
	public static CompactionReason fromCode(String code) {
		CompactionReason reason = CODE_MAP.get(code);
		if (reason == null) {
			throw new IllegalArgumentException("未知的CompactionReason编码: " + code);
		}
		return reason;
	}

}
