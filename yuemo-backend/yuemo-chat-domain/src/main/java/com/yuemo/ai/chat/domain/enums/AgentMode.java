package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Agent 模式枚举。
 * <p>
 * 标识 Agent 在系统中的角色类型，影响调度行为。 遵循 CLAUDE.md 枚举规范：code + desc + @JsonValue + fromCode。
 * </p>
 * <p>
 * 三种模式：
 * </p>
 * <ul>
 * <li>{@link #PRIMARY} - 主 Agent，可作为会话的默认 Agent，直接面向用户</li>
 * <li>{@link #SUBAGENT} - 子 Agent，只能通过 Agent 工具被主 Agent 调度</li>
 * <li>{@link #ALL} - 两者皆可，既可作为主 Agent 也可作为子 Agent</li>
 * </ul>
 */
public enum AgentMode {

	PRIMARY("primary", "主 Agent"), SUBAGENT("subagent", "子 Agent"), ALL("all", "两者皆可");

	private static final Map<String, AgentMode> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(AgentMode::code, Function.identity()));

	private final String code;

	private final String desc;

	AgentMode(String code, String desc) {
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
	public static AgentMode fromCode(String code) {
		AgentMode mode = CODE_MAP.get(code);
		if (mode == null) {
			throw new IllegalArgumentException("未知的 Agent 模式 code: " + code);
		}
		return mode;
	}

	/** 是否可作为主 Agent */
	public boolean canBePrimary() {
		return this == PRIMARY || this == ALL;
	}

	/** 是否可作为子 Agent */
	public boolean canBeSubagent() {
		return this == SUBAGENT || this == ALL;
	}

}
