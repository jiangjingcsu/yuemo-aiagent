package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Embedding 向量化配置段（顶级 record，独立于 ChatSettings）。
 * <p>
 * providers 为 Map 结构，用户可配置多个 provider，每个 provider 支持多个模型
 * （{@link EmbeddingProviderDefinition#models()}）。<b>不再含默认模型选择</b>：使用哪个 provider+model
 * 组合由用户在 {@code memory.embeddingModel}（见 {@code ChatSettings.MemorySection}）
 * 中选择，避免「出厂默认」语义与用户显式选择冲突。
 * </p>
 * <p>
 * <b>独立配置体系</b>：不再属于 {@code ChatSettings.MemorySection.Embedding}（原 Ollama 硬编码配置）， 本
 * record 描述多 provider 的 embedding 能力配置。无 yml 默认值，纯用户配置；未配置 provider 时记忆向量化 不可用（由
 * {@code ToolReachabilityAnalyser} 降级为记忆不可达，记忆工具不召入）。
 * </p>
 *
 * @param providers Embedding 提供商映射（key 为提商标识，如 "aliyun"、"ollama"）
 */
public record EmbeddingSettings(Map<String, EmbeddingProviderDefinition> providers) {

	public EmbeddingSettings {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/** 默认空配置（未配置 Embedding 时使用） */
	public static EmbeddingSettings empty() {
		return new EmbeddingSettings(Map.of());
	}

}
