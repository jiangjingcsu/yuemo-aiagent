package com.yuemo.ai.chat.infrastructure.tts.provider.volcengine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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

import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 火山引擎（ByteDance）TTS Provider 实现 —— 豆包语音合成大模型 2.0。
 * <p>
 * 调用火山引擎「单向流式语音合成 HTTP」接口（{@code https://openspeech.bytedance.com/api/v3/tts/unidirectional}），
 * 一次性输入文本，基于 HTTP Chunked 协议逐块返回音频，通过 {@link TtsAudioConsumer} 分块推送。
 * </p>
 * <p>
 * <b>鉴权</b>：2.0 HTTP 接口<b>不需要 App ID</b>，使用三个鉴权头：
 * <ul>
 * <li>{@code X-Api-Key}：API Key，从控制台「API Key 管理」获取，对应 provider 级 apiKey 字段；</li>
 * <li>{@code X-Api-Resource-Id}：模型版本（如 {@code seed-tts-2.0}），取自 model 参数 {@code resourceId}；</li>
 * <li>{@code X-Api-Request-Id}：客户端请求 ID，uuid 随机字符串。</li>
 * </ul>
 * 旧 v1 的 appid / cluster / Bearer access_token 已不再使用。
 * </p>
 * <p>
 * <b>请求体三段结构</b>（对齐前端 schema 的 model 参数）：
 * <ul>
 * <li>{@code req_params}：{@code text}（合成文本）、{@code speaker}（音色 ID，必填）；</li>
 * <li>{@code audio_params}：{@code format}、{@code sample_rate}、{@code speech_rate}、{@code loudness_rate}、
 * {@code enable_subtitle}；</li>
 * <li>{@code additions}：{@code silence_duration}（末尾静音时长），仅当 &gt;0 时传入。</li>
 * </ul>
 * </p>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link TtsProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #synthesize} 时传入 modelKey， 从
 * {@code def.models().get(modelKey).params()} 取 {@code resourceId/speaker/format/sampleRate/speechRate/loudnessRate/silenceDuration}
 * 参数。 modelKey 为 null 时取 provider 内第一个模型兜底。
 * </p>
 * <p>
 * <b>流式响应解析</b>：HTTP 200 建立连接后，响应体为流式逐行 JSON（每行一个独立对象）。 每行取 {@code code}
 * 校验状态（0 为成功），取 {@code data} 字段（base64 编码的音频块）解码后回调
 * {@link TtsAudioConsumer#onChunk}。读完整条流（EOF）后视为合成结束，回调 {@code onComplete}。
 * </p>
 * <p>
 * <b>天花板</b>：当前使用单向流式 HTTP（逐块返回音频）。火山引擎同时支持双向流式合成（边说边改文本），
 * 本项目为整句输入场景，无需双向，且 HTTP 实现比原生 WebSocket 更简单，后续如需低首音实时交互可切 WebSocket。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["synthesize(request, modelKey, consumer)"] --> B{"apiKey 已配置?"}
 *     B -- 否 --> C["consumer.onError(IllegalStateException)"]
 *     B -- 是 --> D["resolveModel(modelKey)"]
 *     D --> E{"模型存在?"}
 *     E -- 否 --> F["consumer.onError(IllegalStateException)"]
 *     E -- 是 --> G["构造请求体 req_params / audio_params / additions"]
 *     G --> H["POST baseUrl（或默认 v3 端点），带 X-Api-Key / Resource-Id / Request-Id"]
 *     H --> I{"HTTP 200?"}
 *     I -- 否 --> J["读取错误 body → consumer.onError"]
 *     I -- 是 --> K["逐行解析流式 JSON"]
 *     K --> L{"行内 code == 0?"}
 *     L -- 否 --> M["consumer.onError（带 code/message）"]
 *     L -- 是 --> N["取 data(base64) 解码 → consumer.onChunk"]
 *     N --> O{"流 EOF?"}
 *     O -- 否 --> K
 *     O -- 是 --> P{"是否收到过音频?"}
 *     P -- 是 --> Q["consumer.onComplete"]
 *     P -- 否 --> R["consumer.onError（空音频）"]
 * ```
 * @formatter:on
 */
@Slf4j
public class VolcengineTtsProvider implements TtsProvider {

	/** 合成请求 connect 超时 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** 合成请求 read 超时（单向流式，长句流可能持续 30 秒以上，通道持续读取直到 EOF） */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

	/** params Map 中火山引擎 2.0 参数的 key（对齐前端 tts-field-schemas volcengine modelFields） */
	private static final String PARAM_RESOURCE_ID = "resourceId";

	private static final String PARAM_SPEAKER = "speaker";

	private static final String PARAM_FORMAT = "format";

	private static final String PARAM_SAMPLE_RATE = "sampleRate";

	private static final String PARAM_SPEECH_RATE = "speechRate";

	private static final String PARAM_LOUDNESS_RATE = "loudnessRate";

	private static final String PARAM_ENABLE_SUBTITLE = "enableSubtitle";

	private static final String PARAM_SILENCE_DURATION = "silenceDuration";

	private final TtsProviderDefinition def;

	private final ObjectMapper objectMapper;

	private final HttpClient httpClient;

	public VolcengineTtsProvider(TtsProviderDefinition def, ObjectMapper objectMapper) {
		this.def = def;
		this.objectMapper = objectMapper;
		this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
	}

	@Override
	public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
		try {
			if (!def.hasApiKey()) {
				consumer.onError(new IllegalStateException("火山引擎 API Key（X-Api-Key）未配置"));
				return;
			}

			TtsModelDefinition modelDef = resolveModel(modelKey);
			if (modelDef == null) {
				consumer.onError(new IllegalStateException("未找到 TTS 模型: " + modelKey + "，请先在 provider 下添加模型"));
				return;
			}

			// baseUrl 留空时由领域模型按 type 使用默认端点（TtsProviderDefinition.effectiveBaseUrl）
			String apiUrl = def.effectiveBaseUrl();
			String resourceId = ProviderParamUtils.getParamString(modelDef.params(), PARAM_RESOURCE_ID, "seed-tts-2.0");

			// 构造请求体
			byte[] requestBody = buildRequestBody(request.text(), modelDef.params());

			// POST 到单向流式端点，鉴权头 X-Api-Key / X-Api-Resource-Id / X-Api-Request-Id
			HttpRequest httpRequest = HttpRequest.newBuilder()
				.uri(URI.create(apiUrl))
				.header("Content-Type", "application/json")
				.header("X-Api-Key", def.apiKey())
				.header("X-Api-Resource-Id", resourceId)
				.header("X-Api-Request-Id", UUID.randomUUID().toString())
				.timeout(READ_TIMEOUT)
				.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
				.build();

			HttpResponse<InputStream> response = httpClient.send(httpRequest,
					HttpResponse.BodyHandlers.ofInputStream());
			int statusCode = response.statusCode();

			// 2.0 流式：HTTP 200 仅表示建立连接，真正的错误在流内逐行 JSON 的 code 字段
			if (statusCode != 200) {
				String errorBody = readErrorBody(response.body());
				log.warn("[TTS] 火山引擎合成失败: status={}, body={}", statusCode, errorBody);
				consumer.onError(new IllegalStateException("火山引擎 TTS 合成失败: HTTP " + statusCode + " - " + errorBody));
				return;
			}

			// 逐行解析流式 JSON，收到过音频则闭合成功，否则判空音频失败（onError 与 onComplete 互斥）
			boolean hasChunks = parseStream(response.body(), consumer);
			if (hasChunks) {
				consumer.onComplete();
			}
			else {
				consumer.onError(new IllegalStateException("火山引擎 TTS 未返回任何音频数据"));
			}
		}
		catch (Exception e) {
			log.error("[TTS] 火山引擎合成失败: {}", e.getMessage(), e);
			consumer.onError(e);
		}
	}

	/**
	 * 解析模型定义：优先按 modelKey 查找，为 null 时取第一个模型兜底。
	 */
	private TtsModelDefinition resolveModel(String modelKey) {
		return ProviderParamUtils.resolveModel(def.models(), modelKey);
	}

	/**
	 * 构造火山引擎 2.0 TTS JSON 请求体。
	 * <p>
	 * 参考火山引擎单向流式语音合成 HTTP API：<br>
	 * {@code https://www.volcengine.com/docs/6561/2528925}
	 * </p>
	 * <p>
	 * 音频参数均对齐前端 schema 的 model 参数 key；音色 ID 后端兜底为 2.0 示例音色（前端 schema 标记必填）；
	 * {@code silence_duration} 属于 {@code additions}，且仅当 &gt;0 时才传入，避免用 0 覆盖服务端默认行为。
	 * </p>
	 */
	private byte[] buildRequestBody(String text, Map<String, Object> params) {
		String speaker = ProviderParamUtils.getParamString(params, PARAM_SPEAKER, "zh_female_vv_uranus_bigtts");
		String format = ProviderParamUtils.getParamString(params, PARAM_FORMAT, "mp3");
		int sampleRate = ProviderParamUtils.getParamInt(params, PARAM_SAMPLE_RATE, 24000);
		int speechRate = ProviderParamUtils.getParamInt(params, PARAM_SPEECH_RATE, 0);
		int loudnessRate = ProviderParamUtils.getParamInt(params, PARAM_LOUDNESS_RATE, 0);
		boolean enableSubtitle = "true"
			.equals(ProviderParamUtils.getParamString(params, PARAM_ENABLE_SUBTITLE, "false"));
		int silenceDuration = ProviderParamUtils.getParamInt(params, PARAM_SILENCE_DURATION, 0);

		Map<String, Object> reqParams = new HashMap<>(4);
		reqParams.put("text", text);
		reqParams.put("speaker", speaker);

		Map<String, Object> audioParams = new HashMap<>(8);
		audioParams.put("format", format);
		audioParams.put("sample_rate", sampleRate);
		audioParams.put("speech_rate", speechRate);
		audioParams.put("loudness_rate", loudnessRate);
		audioParams.put("enable_subtitle", enableSubtitle);

		Map<String, Object> body = new HashMap<>(4);
		body.put("req_params", reqParams);
		body.put("audio_params", audioParams);

		// silence_duration 在 additions 下，仅当用户设置 &gt;0 时才传
		if (silenceDuration > 0) {
			Map<String, Object> additions = new HashMap<>(1);
			additions.put("silence_duration", silenceDuration);
			body.put("additions", additions);
		}

		return ProviderParamUtils.toJsonBytes(objectMapper, body);
	}

	/**
	 * 逐行解析单向流式响应，将每行 {@code data}（base64 音频块）解码后回调 {@link TtsAudioConsumer#onChunk}。
	 * <p>
	 * 行内 {@code code} 非 0 视为合成错误，直接抛出（由外层 catch 统一转 {@code onError}）。 读至流 EOF 视为流结束。
	 * </p>
	 * @param body 响应输入流（HTTP Chunked，逐行 JSON）
	 * @param consumer 音频消费回调
	 * @return 是否收到过至少一个音频块；false 表示流结束但无音频
	 */
	private boolean parseStream(InputStream body, TtsAudioConsumer consumer) throws IOException {
		boolean hasChunks = false;
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.isBlank()) {
					continue;
				}
				JsonNode node = objectMapper.readTree(line);
				int code = node.path("code").asInt(0);
				// 20000000 为「音频合成结束」的成功码，读到即表示流结束，退出循环
				if (code == 20000000) {
					break;
				}
				// code 非 0 且非结束码，视为真正的合成错误
				if (code != 0) {
					String message = node.path("message").asText("");
					throw new IllegalStateException("火山引擎 TTS 流式合成错误: code=" + code + ", message=" + message);
				}
				String data = node.path("data").asString(null);
				if (data != null && !data.isEmpty()) {
					byte[] audio = Base64.getDecoder().decode(data);
					if (audio.length > 0) {
						consumer.onChunk(audio);
						hasChunks = true;
					}
				}
			}
		}
		return hasChunks;
	}

	/**
	 * 读取非 200 响应体的错误内容（流式端点 status != 200 时 body 为完整错误 JSON，量小，直接读完）。
	 */
	private String readErrorBody(InputStream body) {
		if (body == null) {
			return "(空响应)";
		}
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
			StringBuilder sb = new StringBuilder();
			String line;
			while ((line = reader.readLine()) != null) {
				sb.append(line);
			}
			return sb.length() == 0 ? "(空响应)" : sb.toString();
		}
		catch (IOException e) {
			return "(读取错误响应失败: " + e.getMessage() + ")";
		}
	}

}