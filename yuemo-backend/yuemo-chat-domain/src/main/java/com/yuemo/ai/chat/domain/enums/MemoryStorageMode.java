package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 记忆存储范式枚举 — 两级配置模型顶层分界。
 * <p>
 * 范式按「是否需要嵌入式模型」划分：文档型存文档本身（markdown/txt/html，零 embedding 依赖）； 向量化必须 embedding（底层引擎
 * file/chroma）。两范式并列可切换。
 * </p>
 */
public enum MemoryStorageMode {

	/** 文档型存储：存文档本身，无需嵌入模型 */
	DOCUMENT("document"),

	/** 向量化存储：必须嵌入模型（底层引擎 file/chroma） */
	VECTOR("vector");

	private static final Map<String, MemoryStorageMode> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(MemoryStorageMode::code, Function.identity()));

	private final String code;

	MemoryStorageMode(String code) {
		this.code = code;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException（配置写盘/加载时 fail-fast） */
	@JsonCreator
	public static MemoryStorageMode fromCode(String code) {
		MemoryStorageMode mode = code == null ? null : CODE_MAP.get(code);
		if (mode == null) {
			throw new IllegalArgumentException("未知的存储范式 code: " + code + "（可选: "
					+ Arrays.stream(values()).map(MemoryStorageMode::code).collect(Collectors.joining(", ")) + "）");
		}
		return mode;
	}

}
