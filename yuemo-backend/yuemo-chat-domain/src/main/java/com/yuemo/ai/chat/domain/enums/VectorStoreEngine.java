package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 向量库底层引擎枚举（memory.vectorStore.engine）。
 * <p>
 * 引擎是封闭集合：新增引擎只需在本枚举加一个常量 + 在 infrastructure 的 engine 包实现 {@code MemoryStoreEngineModule}
 * 并注册为 Bean；{@code @JsonCreator} 自动纳入 PATCH 白名单、 {@code ChatSettingsMetadataProvider}
 * 自动派生前端下拉选项，{@code MemoryStoreEngines} 启动自检 （枚举全覆盖）保证漏注册模块时启动即失败。
 * </p>
 */
public enum VectorStoreEngine {

	/** 本地 JSON 文件引擎（默认，无外部依赖） */
	FILE("file"),

	/** Chroma 向量数据库（HTTP，需连接参数 engineParams.chroma） */
	CHROMA("chroma"),

	/** Milvus 向量数据库（gRPC，需连接参数 engineParams.milvus） */
	MILVUS("milvus");

	private static final Map<String, VectorStoreEngine> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(VectorStoreEngine::code, Function.identity()));

	private final String code;

	VectorStoreEngine(String code) {
		this.code = code;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException（配置写盘/加载时 fail-fast） */
	@JsonCreator
	public static VectorStoreEngine fromCode(String code) {
		VectorStoreEngine engine = code == null ? null : CODE_MAP.get(code);
		if (engine == null) {
			throw new IllegalArgumentException("未知的向量引擎 code: " + code + "（可选: "
					+ Arrays.stream(values()).map(VectorStoreEngine::code).collect(Collectors.joining(", ")) + "）");
		}
		return engine;
	}

}
