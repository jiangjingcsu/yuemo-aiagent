package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TTS 单个模型定义（provider 内的一个模型配置）。
 * <p>
 * 对齐 {@code ChatSettingsModel} 的设计哲学：一个 provider 支持多个模型，每个模型独立配置合成参数。 {@code params} 为通用
 * Map 结构，由各 provider 实现按 type 自行解析—— 例如百度 TTS 从 params 取
 * {@code per/spd/pit/vol/aue}，DashScope 从 params 取 {@code model/voice/format/sampleRate}。
 * </p>
 * <p>
 * 选用 Map 而非强类型多态的原因：不同 provider type 的参数集合差异大（百度有 spd/pit/vol 数值型， DashScope 有 voice
 * 字符串型），强类型 sealed interface + 子类会引入多态序列化复杂度。 Map + 前端字段 schema 驱动渲染更简洁，且新增 provider type
 * 只需追加前端 schema + 后端 factory case。
 * </p>
 *
 * @param displayName 模型展示名（如「度小美（女声）」），用于设置页卡片展示与下拉选择
 * @param params 模型参数（key 为参数名，value 为参数值），非 null（空时为空 Map）
 * @param delivery 投递方式（"url" 或 "base64"），null/空白时默认 "url"
 */
public record TtsModelDefinition(String displayName, Map<String, Object> params, String delivery) {

	/** delivery 默认值：url（大多数在线 provider 的原生支持形式） */
	public static final String DEFAULT_DELIVERY = "url";

	/** delivery=base64：不经对象存储，直接 base64 编码 */
	public static final String DELIVERY_BASE64 = "base64";

	public TtsModelDefinition {
		params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
		// delivery 为 null/空白时默认 url
		if (delivery == null || delivery.isBlank()) {
			delivery = DEFAULT_DELIVERY;
		}
	}

	/** 是否 base64 投递方式 */
	public boolean isBase64() {
		return DELIVERY_BASE64.equalsIgnoreCase(delivery);
	}

}
