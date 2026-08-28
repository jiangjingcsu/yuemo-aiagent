package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ASR 语音识别配置段（顶级 record，独立于 ChatSettings 与 TtsSettings）。
 * <p>
 * providers 为 Map 结构，用户可配置多个 provider，每个 provider 支持多个模型
 * （{@link AsrProviderDefinition#models()}），通过 {@link #defaultModel()} 选择当前使用的
 * provider+model 组合。
 * </p>
 * <p>
 * <b>ASR 无全局 enabled 开关</b>：是否启用由前端按麦克风进入语音模式时触发（校验默认 ASR 已配置）， 后端只需确认 defaultModel
 * 可解析即可转写。
 * </p>
 * <p>
 * 对齐 {@link TtsSettings} 的设计：ASR 配置体系与 LLM/TTS 配置体系彻底解耦。ASR 配置的加载、缓存、变更通知 由独立的
 * {@code AsrSettingsProvider}/{@code AsrSettingsLoader} 负责。
 * </p>
 *
 * @param defaultModel 默认模型选择器（provider + model 组合），可为 null
 * @param providers ASR 提供商映射（key 为提商标识，如 "dashscope"）
 */
public record AsrSettings(AsrDefaultModel defaultModel, Map<String, AsrProviderDefinition> providers) {

	public AsrSettings {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/** 默认空配置（未配置 ASR 时使用） */
	public static AsrSettings empty() {
		return new AsrSettings(null, Map.of());
	}

}