package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TTS 语音合成配置段（顶级 record，独立于 ChatSettings）。
 * <p>
 * providers 为 Map 结构，用户可配置多个 provider，每个 provider 支持多个模型
 * （{@link TtsProviderDefinition#models()}），通过 {@link #defaultModel()} 选择当前使用的
 * provider+model 组合。
 * </p>
 * <p>
 * 原为 {@code ChatSettings.TtsSettings} 内嵌 record，已拆出为顶级类型， 使 TTS 配置体系与 LLM 配置体系
 * （ChatSettings）彻底解耦。TTS 配置的加载、缓存、变更通知 由独立的
 * {@code TtsSettingsProvider}/{@code TtsSettingsLoader} 负责，不经过
 * {@code ChatSettingsLoader}/{@code BusinessConfigHolder} 的 LLM 配置路径。
 * </p>
 * <p>
 * <b>TTS 开关已 per-session 化</b>：不复存在全局 enabled 开关，是否合成播放由每个 session 的 {@code ttsEnabled}
 * 属性决定（默认关闭）。本配置仅描述 provider/defaultModel/分段策略等能力配置。
 * </p>
 *
 * @param defaultModel 默认模型选择器（provider + model 组合），可为 null
 * @param providers TTS 提供商映射（key 为提商标识，如 "dashscope"）
 * @param bufferSizeChars 流式切句的缓冲区大小（字符数，超此长度强制切分合成）
 * @param triggerPolicy TTS 分段策略标识（"STREAMING" 流式边说边播 / "FULL_TEXT" 全量收齐后播），null 视为
 * "STREAMING"
 * @param maxConcurrentSynthesis 并发合成上限（同一时刻最多同时进行的 TTS 合成数），null 视为默认值
 * {@link #DEFAULT_MAX_CONCURRENT_SYNTHESIS}
 */
public record TtsSettings(TtsDefaultModel defaultModel, Map<String, TtsProviderDefinition> providers,
		Integer bufferSizeChars, String triggerPolicy, Integer maxConcurrentSynthesis) {

	/** 并发合成上限默认值（未配置时使用，多 session 场景避免瞬间拉起过多外部合成进程） */
	public static final int DEFAULT_MAX_CONCURRENT_SYNTHESIS = 100;

	public TtsSettings {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/** 默认空配置（未配置 TTS 时使用） */
	public static TtsSettings empty() {
		return new TtsSettings(null, Map.of(), null, null, null);
	}

	/** 并发合成上限（未配置时返回默认值，调用方无需判空） */
	public int maxConcurrentSynthesisOrDefault() {
		return maxConcurrentSynthesis == null ? DEFAULT_MAX_CONCURRENT_SYNTHESIS : maxConcurrentSynthesis;
	}

	/** 是否全量收齐后播（FULL_TEXT 分段策略） */
	public boolean isFullTextPolicy() {
		return "FULL_TEXT".equalsIgnoreCase(triggerPolicy);
	}

}
