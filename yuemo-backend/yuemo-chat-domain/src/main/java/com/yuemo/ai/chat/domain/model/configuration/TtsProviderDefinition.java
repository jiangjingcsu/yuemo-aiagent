package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单个 TTS 提供商定义（顶级 record，独立于 ChatSettings）。
 * <p>
 * type 驱动 TtsProviderFactory 创建对应的 provider 实例（如 "dashscope"/"baidu"）。 新增 provider 类型只需加
 * factory case + 实现类，不改配置结构。
 * </p>
 * <p>
 * <b>结构对齐 model 页面</b>：一个 provider 支持多个模型（{@link #models()}），每个模型独立配置合成参数
 * （{@link TtsModelDefinition#params()}）。provider 级别仅保留共享字段（baseUrl/apiKey）+ provider 专属
 * 扩展参数（{@link #extra()}，如百度 secretKey）。 原有的 model/voice/format/sampleRate 等单模型字段已下沉到
 * {@link TtsModelDefinition#params()}。
 * </p>
 *
 * @param type provider 类型（如 "dashscope"、"baidu"），驱动 factory 创建
 * @param baseUrl API 基础地址（本地部署时指向本地服务，如 "http://localhost:9880"）
 * @param apiKey API Key（本地部署时可为 null）
 * @param extra provider 专属扩展参数（可为 null/空 Map）。各 provider 自行约定 key 含义， 例如百度 TTS 用
 * {@code extra.secretKey} 存 Secret Key（与 apiKey 一起换 access_token）。 对齐
 * {@code ChatSettingsModel.extraBody} 的设计：JSON 对象透传，provider 内部解析。
 * @param rateLimit 每秒 TTS 合成请求上限（QPS 限速，per-provider 可配）。null 或 ≤0 表示使用默认值
 * {@link #DEFAULT_RATE_LIMIT_PER_SECOND}。用于后端令牌桶限速，避免请求突发触发服务端 429
 * @param models 模型映射（key 为模型标识，value 为模型定义），非 null（空时为空 Map）
 */
public record TtsProviderDefinition(String type, String baseUrl, String apiKey, Map<String, Object> extra,
		Integer rateLimit, Map<String, TtsModelDefinition> models) {

	/** 每秒合成请求上限默认值：3（参考阿里云百炼 RPS=3 限流，未配置时使用） */
	public static final int DEFAULT_RATE_LIMIT_PER_SECOND = 3;

	/** 火山引擎 TTS 单向流式合成端点（baseUrl 留空时使用） */
	public static final String VOLCENGINE_DEFAULT_API_URL = "https://openspeech.bytedance.com/api/v3/tts/unidirectional";

	/** 百度短文本在线合成端点（baseUrl 留空时使用） */
	public static final String BAIDU_DEFAULT_API_URL = "https://tsn.baidu.com/text2audio";

	public TtsProviderDefinition {
		if (type == null || type.isBlank()) {
			throw new IllegalArgumentException("type 不能为空");
		}
		// 允许 null 兜底为空 Map，避免每个 provider 实现都判空
		extra = extra == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
		models = models == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(models));
	}

	/** apiKey 是否已配置（非 null 且非空白） */
	public boolean hasApiKey() {
		return apiKey != null && !apiKey.isBlank();
	}

	/** 每秒合成请求上限（未配置或 ≤0 时返回默认值，调用方无需判空） */
	public int rateLimitOrDefault() {
		return rateLimit == null || rateLimit <= 0 ? DEFAULT_RATE_LIMIT_PER_SECOND : rateLimit;
	}

	/**
	 * 按 type 返回默认合成端点；无默认的 type（如 dashscope，baseUrl 为带 WorkspaceId 的必填完整 URL）返回 null。
	 * <p>
	 * 默认端点解析的单一事实来源：所有消费方（provider 实现/未来的可达性探测）一律经 {@link #effectiveBaseUrl()} 取值，禁止直接读
	 * {@link #baseUrl()} 判空，防止「一方兜底、一方判空」不一致。
	 * </p>
	 */
	public String defaultBaseUrl() {
		return switch (type) {
			case "volcengine" -> VOLCENGINE_DEFAULT_API_URL;
			case "baidu" -> BAIDU_DEFAULT_API_URL;
			default -> null;
		};
	}

	/**
	 * 生效合成端点：baseUrl 留空（null/空白）时按 type 使用默认端点；无默认的 type 返回 null（由 provider 判空报错，保持必填契约）。
	 */
	public String effectiveBaseUrl() {
		return baseUrl == null || baseUrl.isBlank() ? defaultBaseUrl() : baseUrl;
	}

}
