package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Embedding 单个模型定义（provider 内的一个模型配置）。
 * <p>
 * 对齐 {@link TtsModelDefinition} 的设计哲学：一个 provider 支持多个模型，每个模型独立配置向量化参数。 {@code params}
 * 为通用 Map 结构，由各 provider 实现按 type 自行解析—— 例如 OpenAI 兼容 provider 从 params 取
 * {@code model/dimensions}，Ollama provider 从 params 取 {@code model/dimensions}。
 * </p>
 * <p>
 * 选用 Map 而非强类型多态的原因：不同 provider type 的参数集合差异不大（主要是 model + 可选 dimensions）， 但沿用 TTS 的 Map
 * + 前端字段 schema 驱动渲染模式，新增 provider type 只需追加前端 schema + 后端 factory case。
 * </p>
 *
 * @param displayName 模型展示名（如「文本嵌入 3 small」），用于设置页卡片展示与下拉选择
 * @param params 模型参数（key 为参数名，value 为参数值），非 null（空时为空 Map）
 */
public record EmbeddingModelDefinition(String displayName, Map<String, Object> params) {

	public EmbeddingModelDefinition {
		params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
	}

	/** 读取模型参数（缺省返回 null，调用方自行判空兜底） */
	public Object param(String key) {
		return params.get(key);
	}

}
