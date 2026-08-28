package com.yuemo.ai.chat.domain.model.configuration;

/**
 * TTS 默认模型选择器（provider + model 组合）。
 * <p>
 * 对齐 {@code ChatSettingsDefaultModel} 的设计：TTS 启用后，advisor 通过
 * {@code TtsProviderRegistry.getDefaultModel()} 获取本组合，定位到具体的 {@link TtsProvider} 实例与
 * {@link TtsModelDefinition} 参数。
 * </p>
 *
 * @param provider provider 标识（匹配 {@code TtsSettings.providers} Map 的 key）
 * @param model 模型标识（匹配 {@code TtsProviderDefinition.models} Map 的 key）
 */
public record TtsDefaultModel(String provider, String model) {
}
