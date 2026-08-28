package com.yuemo.ai.chat.domain.model.configuration;

/**
 * ASR 默认模型选择器（provider + model 组合）。
 * <p>
 * 对齐 {@link TtsDefaultModel} 的设计：ASR 启用后，通过本组合定位到具体的 {@code AsrProvider} 实例与
 * {@code TtsModelDefinition} 参数。
 * </p>
 *
 * @param provider provider 标识（匹配 {@code AsrSettings.providers} Map 的 key）
 * @param model 模型标识（匹配 {@code AsrProviderDefinition.models} Map 的 key）
 */
public record AsrDefaultModel(String provider, String model) {
}