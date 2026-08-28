package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 配置字段类型枚举。
 * <p>
 * 用于 {@code FieldMeta}
 * 标识字段的渲染与校验类型，前端据此选择合适的表单控件（NInputNumber/NSwitch/NSelect/NInput/只读路径+目录选择）。
 * </p>
 */
public enum ConfigFieldType {

	NUMBER("number", "数值"), BOOLEAN("boolean", "布尔"), STRING("string", "字符串"), ENUM("enum", "枚举"), LIST("list", "列表"),
	PATH("path", "路径");

	private static final Map<String, ConfigFieldType> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(ConfigFieldType::code, Function.identity()));

	private final String code;

	private final String desc;

	ConfigFieldType(String code, String desc) {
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
	public static ConfigFieldType fromCode(String code) {
		ConfigFieldType type = CODE_MAP.get(code);
		if (type == null) {
			throw new IllegalArgumentException("未知的 ConfigFieldType 编码: " + code);
		}
		return type;
	}

}
