package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单个 ASR 提供商定义（顶级 record，独立于 ChatSettings 与 TtsProviderDefinition）。
 * <p>
 * type 驱动 AsrProviderFactory 创建对应的 provider 实例（如 "dashscope"/"baidu"）。 新增 provider 类型只需加
 * factory case + 实现类，不改配置结构。
 * </p>
 * <p>
 * <b>结构对齐 {@link TtsProviderDefinition}</b>：一个 provider
 * 支持多个模型（{@link #models()}），每个模型独立配置转录参数 （{@link TtsModelDefinition#params()}）。provider
 * 级别仅保留共享字段（baseUrl/apiKey）+ provider 专属 扩展参数（{@link #extra()}，如百度 secretKey）。
 * </p>
 *
 * @param type provider 类型（如 "dashscope"、"baidu"），驱动 factory 创建
 * @param baseUrl API 基础地址（本地部署时指向本地服务）
 * @param apiKey API Key（本地部署时可为 null）
 * @param extra provider 专属扩展参数（可为 null/空 Map）。各 provider 自行约定 key 含义， 例如百度 ASR 用
 * {@code extra.secretKey} 存 Secret Key。
 * @param models 模型映射（key 为模型标识，value 为模型定义），非 null（空时为空 Map）
 */
public record AsrProviderDefinition(String type, String baseUrl, String apiKey, Map<String, Object> extra,
		Map<String, TtsModelDefinition> models) {

	public AsrProviderDefinition {
		if (type == null || type.isBlank()) {
			throw new IllegalArgumentException("type 不能为空");
		}
		extra = extra == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
		models = models == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(models));
	}

	/** apiKey 是否已配置（非 null 且非空白） */
	public boolean hasApiKey() {
		return apiKey != null && !apiKey.isBlank();
	}

	/** 火山引擎 ASR HTTP 端点（baseUrl 留空时使用，非流式转写） */
	public static final String VOLCENGINE_DEFAULT_API_URL = "https://openspeech.bytedance.com/api/v1/asr";

	/** 火山引擎 v3 双向流式 WebSocket 端点（baseUrl 留空时使用） */
	public static final String VOLCENGINE_DEFAULT_WS_URL = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async";

	/** 达摩院 DashScope WebSocket 端点（baseUrl 留空时使用） */
	public static final String DASHSCOPE_DEFAULT_WS_URL = "wss://dashscope.aliyuncs.com/api-ws/v1/inference";

	/**
	 * 按 type 返回 HTTP REST 默认端点；无默认的 type 返回 null。
	 * <p>
	 * 默认端点解析的单一事实来源：火山同一 provider 的 HTTP 与 WS 用途默认端点不同，故拆为 {@link #defaultApiUrl()} 与
	 * {@link #defaultWsUrl()} 两个用途维度。所有消费方一律经
	 * {@link #effectiveApiUrl()}/{@link #effectiveWsUrl()} 取值，禁止直接读 {@link #baseUrl()}
	 * 判空。
	 * </p>
	 */
	public String defaultApiUrl() {
		return switch (type) {
			case "volcengine" -> VOLCENGINE_DEFAULT_API_URL;
			default -> null;
		};
	}

	/** 按 type 返回 WebSocket 默认端点；无默认的 type 返回 null */
	public String defaultWsUrl() {
		return switch (type) {
			case "volcengine" -> VOLCENGINE_DEFAULT_WS_URL;
			case "dashscope" -> DASHSCOPE_DEFAULT_WS_URL;
			default -> null;
		};
	}

	/** 生效 HTTP REST 端点：baseUrl 留空时按 type 用默认端点；无默认返回 null（由 provider 判空） */
	public String effectiveApiUrl() {
		return baseUrl == null || baseUrl.isBlank() ? defaultApiUrl() : baseUrl;
	}

	/** 生效 WebSocket 端点：baseUrl 留空时按 type 用默认端点；无默认返回 null（由 provider 判空） */
	public String effectiveWsUrl() {
		return baseUrl == null || baseUrl.isBlank() ? defaultWsUrl() : baseUrl;
	}

}