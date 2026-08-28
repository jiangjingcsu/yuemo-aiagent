package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ASR 配置段值（GET/PATCH /api/config/asr 返回值）。
 *
 * <p>
 * ASR 段是 settings.json 中无 yml 默认值的顶层段（与 model/tts 段同级）， 由 {@code defaultModel}、
 * {@code providers} 两字段组成。定义本类型作为段级 GET/PATCH 的统一返回值。ASR 无全局 enabled 开关，
 * 是否启用由前端按麦克风进入语音模式时触发。
 * </p>
 *
 * @param defaultModel 默认模型选择器（provider + model 组合），可为 null
 * @param providers ASR 提供商映射（key 为提商标识），非 null（空时为空 Map）
 */
public record AsrSegmentValue(AsrDefaultModel defaultModel, Map<String, AsrProviderDefinition> providers) {

	public AsrSegmentValue {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/**
	 * 从 AsrSettings 投影出 ASR 段值。
	 * @param asr ASR 配置（可为 null，视为未配置）
	 * @return ASR 段值
	 */
	public static AsrSegmentValue from(AsrSettings asr) {
		if (asr == null) {
			return new AsrSegmentValue(null, Map.of());
		}
		return new AsrSegmentValue(asr.defaultModel(), asr.providers());
	}

}