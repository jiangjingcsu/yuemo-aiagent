package com.yuemo.ai.chat.domain.model.memory;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 记忆 ID 值对象 — branded string，前缀 "mem_"。
 *
 * @param value ID 字符串，以 "mem_" 前缀
 */
public record MemoryId(@JsonValue String value) {

	private static final String PREFIX = "mem_";

	public MemoryId {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("记忆 ID 不能为空");
		}
		if (!value.startsWith(PREFIX)) {
			throw new IllegalArgumentException("记忆 ID 必须以 '" + PREFIX + "' 前缀: " + value);
		}
	}

	/** 创建新的记忆 ID */
	public static MemoryId generate() {
		return new MemoryId(PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
	}

	/** 从字符串构造（用于反序列化） */
	@JsonCreator
	public static MemoryId of(String value) {
		return new MemoryId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
