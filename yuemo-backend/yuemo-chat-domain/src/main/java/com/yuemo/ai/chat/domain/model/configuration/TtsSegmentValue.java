package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TTS 配置段值（GET/PATCH /api/config/tts 返回值）。
 *
 * <p>
 * TTS 段是 settings.json 中无 yml 默认值的顶层段（与 model 段同级）， 由 {@code defaultModel}、
 * {@code providers}、{@code bufferSizeChars}、{@code triggerPolicy}、{@code maxConcurrentSynthesis}
 * 五字段组成。定义本类型作为段级 GET/PATCH 的统一返回值。TTS 开关已 per-session 化，本段不再含全局 enabled 字段。
 * </p>
 *
 * @param defaultModel 默认模型选择器（provider + model 组合），可为 null
 * @param providers TTS 提供商映射（key 为提商标识），非 null（空时为空 Map）
 * @param bufferSizeChars 流式切句的缓冲区大小（字符数），可为 null 使用默认值 50
 * @param triggerPolicy TTS 分段策略标识（"STREAMING" 流式边说边播 / "FULL_TEXT" 全量收齐后播），可为 null 视为
 * "STREAMING"
 * @param maxConcurrentSynthesis 并发合成上限（同一时刻最多同时进行的 TTS 合成数），可为 null 使用默认值
 * {@link TtsSettings#DEFAULT_MAX_CONCURRENT_SYNTHESIS}
 */
public record TtsSegmentValue(TtsDefaultModel defaultModel, Map<String, TtsProviderDefinition> providers,
		Integer bufferSizeChars, String triggerPolicy, Integer maxConcurrentSynthesis) {

	public TtsSegmentValue {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/**
	 * 从 TtsSettings 投影出 TTS 段值。
	 * @param tts TTS 配置（可为 null，视为未配置）
	 * @return TTS 段值
	 */
	public static TtsSegmentValue from(TtsSettings tts) {
		if (tts == null) {
			return new TtsSegmentValue(null, Map.of(), null, null, null);
		}
		return new TtsSegmentValue(tts.defaultModel(), tts.providers(), tts.bufferSizeChars(), tts.triggerPolicy(),
				tts.maxConcurrentSynthesis());
	}

}
