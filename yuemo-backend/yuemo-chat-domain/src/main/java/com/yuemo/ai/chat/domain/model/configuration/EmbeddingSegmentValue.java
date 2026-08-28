package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Embedding 配置段值（GET/PATCH /api/config/embedding 返回值）。
 *
 * <p>
 * Embedding 段是 settings.json 中无 yml 默认值的顶层段（与 tts/asr 段同级）， 仅由 {@code providers}
 * 字段组成。使用哪个 provider+model 组合由用户在 {@code memory.embeddingModel}（memory 段）中选择，
 * 本段不再承载默认模型选择。定义本类型作为段级 GET/PATCH 的统一返回值。
 * </p>
 *
 * @param providers Embedding 提供商映射（key 为提商标识），非 null（空时为空 Map）
 */
public record EmbeddingSegmentValue(Map<String, EmbeddingProviderDefinition> providers) {

	public EmbeddingSegmentValue {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/**
	 * 从 EmbeddingSettings 投影出 Embedding 段值。
	 * @param settings Embedding 配置（可为 null，视为未配置）
	 * @return Embedding 段值
	 */
	public static EmbeddingSegmentValue from(EmbeddingSettings settings) {
		if (settings == null) {
			return new EmbeddingSegmentValue(Map.of());
		}
		return new EmbeddingSegmentValue(settings.providers());
	}

}
