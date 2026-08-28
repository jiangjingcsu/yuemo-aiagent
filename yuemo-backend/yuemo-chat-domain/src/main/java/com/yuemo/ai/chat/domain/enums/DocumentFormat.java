package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 文档型存储格式枚举（memory.documentStore.format）。
 * <p>
 * 格式是封闭集合：当前仅支持 markdown，规划中后续追加 txt/html（对应 {@code MarkdownMemoryRepository}
 * 之外的解析器）。新增格式只需在本枚举加常量，校验白名单自动生效。
 * </p>
 */
public enum DocumentFormat {

	/** Markdown 文档（当前唯一支持的格式） */
	MARKDOWN("markdown");

	// ponytail: 预留扩展点 —— 后续加 txt/html 时在此补充常量即可。

	private static final Map<String, DocumentFormat> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(DocumentFormat::code, Function.identity()));

	private final String code;

	DocumentFormat(String code) {
		this.code = code;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException（配置写盘/加载时 fail-fast） */
	@JsonCreator
	public static DocumentFormat fromCode(String code) {
		DocumentFormat format = code == null ? null : CODE_MAP.get(code);
		if (format == null) {
			throw new IllegalArgumentException("未知的文档格式 code: " + code + "（可选: "
					+ Arrays.stream(values()).map(DocumentFormat::code).collect(Collectors.joining(", ")) + "）");
		}
		return format;
	}

}
