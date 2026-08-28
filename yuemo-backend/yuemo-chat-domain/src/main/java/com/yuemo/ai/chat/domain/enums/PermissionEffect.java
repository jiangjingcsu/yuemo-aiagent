package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 权限效果枚举。
 * <p>
 * 标识权限规则匹配后的执行效果，支持三态评估：允许、拒绝、询问。 遵循 CLAUDE.md 枚举规范：code + desc + @JsonValue + fromCode。
 * </p>
 * <p>
 * 三态评估语义：
 * </p>
 * <ul>
 * <li>{@link #ALLOW} - 允许执行（无弹窗）</li>
 * <li>{@link #DENY} - 拒绝执行（无弹窗）</li>
 * <li>{@link #ASK} - 需要用户确认（弹窗询问）</li>
 * </ul>
 */
public enum PermissionEffect {

	ALLOW("allow", "允许"), DENY("deny", "拒绝"), ASK("ask", "询问");

	private static final Map<String, PermissionEffect> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(PermissionEffect::code, Function.identity()));

	private final String code;

	private final String desc;

	PermissionEffect(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException */
	@JsonCreator
	public static PermissionEffect fromCode(String code) {
		PermissionEffect effect = CODE_MAP.get(code);
		if (effect == null) {
			throw new IllegalArgumentException("未知的权限效果 code: " + code);
		}
		return effect;
	}

}
