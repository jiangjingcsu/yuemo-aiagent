package com.yuemo.ai.chat.infrastructure.asr.provider.volcengine;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.asr.AsrRequest;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 火山引擎（ByteDance）ASR Provider 实现。
 * <p>
 * 调用火山引擎「语音识别」HTTP REST API，将音频文件转录为文字。
 * 流程：下载音频 → base64 编码 → POST 到 ASR 端点 → 解析转录结果。
 * </p>
 * <p>
 * <b>鉴权</b>：火山引擎使用 Bearer Token（access_token），在 provider 级别配置 apiKey 中传入。
 * appid 和 cluster 在 model 级别的 params 中配置，支持不同模型使用不同的 appid/cluster。
 * </p>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link AsrProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #transcribe} 时传入 modelKey， 从
 * {@code def.models().get(modelKey).params()} 取 {@code appid/cluster/format/rate}
 * 参数。modelKey 为 null 时取 provider 内第一个模型兜底。
 * </p>
 * <p>
 * <b>天花板</b>：当前使用同步 REST API（短音频，≤1 分钟），
 * 长音频转录需使用 WebSocket 流式或 submit-task 异步接口。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["transcribe(request, modelKey)"] --> B{"apiKey 已配置?"}
 *     B -- 否 --> C["throw IllegalStateException"]
 *     B -- 是 --> D["resolveModel(modelKey)"]
 *     D --> E{"模型存在?"}
 *     E -- 否 --> F["throw IllegalStateException"]
 *     E -- 是 --> G["下载音频文件"]
 *     G --> H["base64 编码音频数据"]
 *     H --> I["构造 JSON 请求体"]
 *     I --> J["POST baseUrl（或默认端点）"]
 *     J --> K{"HTTP 200 且 code=0?"}
 *     K -- 是 --> L["解析 transcription 结果并返回"]
 *     K -- 否 --> M["throw IllegalStateException"]
 * ```
 * @formatter:on
 */
@Slf4j
public class VolcengineAsrProvider implements AsrProvider {

	/** ASR 请求 connect 超时 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** ASR 请求 read 超时 */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

	/** params Map 中火山引擎 ASR 参数的 key */
	private static final String PARAM_APPID = "appid";

	private static final String PARAM_CLUSTER = "cluster";

	private static final String PARAM_FORMAT = "format";

	private static final String PARAM_RATE = "rate";

	private final AsrProviderDefinition def;

	private final ObjectMapper objectMapper;

	private final HttpClient apiClient;

	private final ObjectStoragePort storage;

	public VolcengineAsrProvider(AsrProviderDefinition def, ObjectMapper objectMapper, ObjectStoragePort storage) {
		this.def = def;
		this.objectMapper = objectMapper;
		this.apiClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		this.storage = storage;
	}

	@Override
	public String transcribe(AsrRequest request, String modelKey) {
		if (!def.hasApiKey()) {
			throw new IllegalStateException("火山引擎 API Key（access_token）未配置");
		}

		TtsModelDefinition modelDef = resolveModel(modelKey);
		if (modelDef == null) {
			throw new IllegalStateException("未找到 ASR 模型: " + modelKey + "，请先在 provider 下添加模型");
		}

		try {
			// 1. 取音频字节：按模型 delivery 决定 base64 直接解码或 url 走对象存储
			byte[] audioData = ProviderParamUtils.loadAudioBytes(storage, request, modelDef.isBase64());

			// 2. 构造请求体
			byte[] requestBody = buildRequestBody(audioData, modelDef.params());

			// 3. 调用 ASR API
			// baseUrl 留空时由领域模型按 type 使用默认端点（AsrProviderDefinition.effectiveApiUrl）
			String apiUrl = def.effectiveApiUrl();
			HttpRequest httpRequest = HttpRequest.newBuilder()
				.uri(URI.create(apiUrl))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + def.apiKey())
				.timeout(READ_TIMEOUT)
				.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
				.build();

			HttpResponse<byte[]> response = apiClient.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
			int statusCode = response.statusCode();
			byte[] body = response.body();

			if (statusCode != 200 || body == null || body.length == 0) {
				String errorBody = body != null ? new String(body, StandardCharsets.UTF_8) : "(空响应)";
				throw new IllegalStateException("火山引擎 ASR 调用失败: HTTP " + statusCode + " - " + errorBody);
			}

			// 4. 解析结果
			@SuppressWarnings("unchecked")
			Map<String, Object> result = objectMapper.readValue(body, Map.class);
			String transcription = extractTranscription(result);
			if (transcription == null || transcription.isBlank()) {
				throw new IllegalStateException("ASR 转录结果为空，音频可能无有效语音内容");
			}
			log.info("[ASR] 火山引擎转录完成: {} 字符", transcription.length());
			return transcription;
		}
		catch (IllegalStateException e) {
			throw e;
		}
		catch (Exception e) {
			throw new IllegalStateException("火山引擎 ASR 转录失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 解析模型定义：优先按 modelKey 查找，为 null 时取第一个模型兜底。
	 */
	private TtsModelDefinition resolveModel(String modelKey) {
		return ProviderParamUtils.resolveModel(def.models(), modelKey);
	}

	/**
	 * 构造火山引擎 ASR JSON 请求体。
	 * <p>
	 * 音频数据 base64 编码后包裹在 audio 字段中发送。 参考火山引擎语音识别 API 文档：<br>
	 * {@code https://www.volcengine.com/docs/6561/80818}
	 * </p>
	 */
	private byte[] buildRequestBody(byte[] audioData, Map<String, Object> params) {
		// appid 已从 model 级 params 迁移到 provider 级 extra（对齐前端 schema），优先读 extra，回退 params
		// 兼容旧配置
		String appid = readExtra(PARAM_APPID);
		if (appid.isBlank()) {
			appid = ProviderParamUtils.getParamString(params, PARAM_APPID, "");
		}
		String cluster = ProviderParamUtils.getParamString(params, PARAM_CLUSTER, "");
		String format = ProviderParamUtils.getParamString(params, PARAM_FORMAT, "wav");
		int rate = ProviderParamUtils.getParamInt(params, PARAM_RATE, 16000);

		// 音频数据 base64 编码
		String audioBase64 = Base64.getEncoder().encodeToString(audioData);

		Map<String, Object> body = new HashMap<>(4);

		Map<String, Object> app = new HashMap<>(3);
		app.put("appid", appid);
		app.put("token", def.apiKey());
		app.put("cluster", cluster);
		body.put("app", app);

		body.put("user", Map.of("uid", "anonymous"));

		Map<String, Object> audio = new HashMap<>(5);
		audio.put("format", format);
		audio.put("rate", rate);
		audio.put("bits", 16);
		audio.put("channel", 1);
		// ponytail: 音频数据直接 base64 编码后放入 audio.data 字段，无需额外上传
		audio.put("data", audioBase64);
		body.put("audio", audio);

		Map<String, Object> request = new HashMap<>(4);
		request.put("reqid", UUID.randomUUID().toString().replace("-", ""));
		request.put("nbest", 1);
		request.put("operation", "query");
		request.put("result_type", "full");
		body.put("request", request);

		return ProviderParamUtils.toJsonBytes(objectMapper, body);
	}

	/** 读取 Provider 级 extra 中的 appid。 */
	private String readExtra(String key) {
		Object value = def.extra().get(key);
		return value == null ? "" : value.toString();
	}

	@SuppressWarnings("unchecked")
	private String extractTranscription(Map<String, Object> result) {
		// 火山引擎 ASR 返回格式：{ "code": 0, "message": "...", "result": [ { "text": "..." } ] }
		Object codeObj = result.get("code");
		if (codeObj instanceof Number code && code.intValue() != 0) {
			String msg = (String) result.getOrDefault("message", "未知错误");
			throw new IllegalStateException("火山引擎 ASR 返回错误: code=" + code + ", message=" + msg);
		}

		Object resultObj = result.get("result");
		if (resultObj instanceof Iterable<?> resultList) {
			for (Object item : resultList) {
				if (item instanceof Map<?, ?> itemMap) {
					Object text = itemMap.get("text");
					if (text != null) {
						return text.toString();
					}
				}
			}
		}
		return null;
	}

}