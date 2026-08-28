package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 单个 Embedding 提供商定义（顶级 record，独立于 ChatSettings）。
 * <p>
 * type 驱动 {@code EmbeddingProviderFactory} 创建对应的 {@code EmbeddingModel} 实例（如
 * "openai"/"ollama"）。 新增 provider 类型只需加 factory case + 实现类，不改配置结构。
 * </p>
 * <p>
 * <b>结构对齐 TTS/model 页面</b>：一个 provider 支持多个模型（{@link #models()}），每个模型独立配置向量化参数
 * （{@link EmbeddingModelDefinition#params()}）。provider
 * 级别仅保留共享字段（baseUrl/apiKey/timeoutSeconds）+ provider 专属扩展参数（{@link #extra()}）。
 * </p>
 * <p>
 * <b>type 语义</b>："openai" 表示 OpenAI 兼容协议（baseUrl 可指向火山方舟/阿里百炼/OpenAI 官方/硅基流动等， 请求/响应结构与
 * OpenAI 一致）；"ollama" 表示本地 Ollama 服务（无需 apiKey）。
 * </p>
 *
 * @param type provider 类型（"openai" / "ollama"），驱动 factory 创建
 * @param baseUrl API 基础地址（如 "https://dashscope.aliyuncs.com/compatible-mode/v1" 或
 * "http://localhost:11434"）
 * @param apiKey API Key（OpenAI 兼容 provider 必填；Ollama 本地可为 null）
 * @param timeoutSeconds 连接/读取超时秒数（null 或 ≤0 时使用默认值 {@link #DEFAULT_TIMEOUT_SECONDS}）
 * @param extra provider 专属扩展参数（可为 null/空 Map）。各 provider 自行约定 key 含义，JSON 对象透传， provider
 * 内部解析
 * @param models 模型映射（key 为模型标识，value 为模型定义），非 null（空时为空 Map）
 */
public record EmbeddingProviderDefinition(String type, String baseUrl, String apiKey, Integer timeoutSeconds,
		Map<String, Object> extra, Map<String, EmbeddingModelDefinition> models) {

	/** 连接/读取超时默认值（秒），未配置时使用 */
	public static final int DEFAULT_TIMEOUT_SECONDS = 30;

	/** OpenAI 兼容协议默认端点（type=openai 且 baseUrl 留空时使用） */
	public static final String OPENAI_DEFAULT_BASE_URL = "https://api.openai.com/v1";

	/**
	 * Ollama 本地默认端点（type=ollama 且 baseUrl 留空时使用，对齐 OllamaApiConstants.DEFAULT_BASE_URL）
	 */
	public static final String OLLAMA_DEFAULT_BASE_URL = "http://localhost:11434";

	public EmbeddingProviderDefinition {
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

	/** 连接/读取超时（未配置或 ≤0 时返回默认值，调用方无需判空） */
	public int timeoutSecondsOrDefault() {
		return timeoutSeconds == null || timeoutSeconds <= 0 ? DEFAULT_TIMEOUT_SECONDS : timeoutSeconds;
	}

	/** 当前 type 的默认端点；未知 type 返回 null */
	public String defaultBaseUrl() {
		return switch (type) {
			case "openai" -> OPENAI_DEFAULT_BASE_URL;
			case "ollama" -> OLLAMA_DEFAULT_BASE_URL;
			default -> null;
		};
	}

	/**
	 * 生效 baseUrl：留空（null/空白）时使用当前 type 的默认端点（兑现前端「留空使用默认端点」契约）；未知 type 返回 null。 所有需要
	 * baseUrl 的消费方（模型构建 / 可达性探测）统一调用本方法，保证参数解析一致，避免出现「工厂已兜底、探测却判空」的不一致。
	 */
	public String effectiveBaseUrl() {
		return baseUrl == null || baseUrl.isBlank() ? defaultBaseUrl() : baseUrl;
	}

}
