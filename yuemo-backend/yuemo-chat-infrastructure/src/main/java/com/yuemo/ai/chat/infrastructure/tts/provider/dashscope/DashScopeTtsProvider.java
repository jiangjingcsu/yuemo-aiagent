package com.yuemo.ai.chat.infrastructure.tts.provider.dashscope;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import lombok.extern.slf4j.Slf4j;

/**
 * 阿里云 DashScope TTS Provider 实现（Qwen-Audio-TTS / CosyVoice v2+ 系列新模型）。
 * <p>
 * 通过百炼「非实时语音合成」HTTP API 将文本合成为语音，返回音频文件 URL 后下载为二进制数据， 通过 {@link TtsAudioConsumer} 推送。
 * </p>
 * <p>
 * <b>Endpoint 变更说明</b>：旧端点 {@code /api/v1/services/aigc/text2audio/generation} 仅支持
 * CosyVoice-v1 / Sambert 系列老模型。Qwen-Audio-TTS / CosyVoice v2+ 系列新模型必须使用新端点
 * {@code /api/v1/services/audio/tts/SpeechSynthesizer}，且 baseUrl 必须是带 WorkspaceId
 * 的业务空间专属域名 {@code https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com}。旧端点调用新模型会被服务端判定为
 * {@code InvalidParameter: url error}。
 * </p>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link TtsProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #synthesize} 时传入 modelKey， 从
 * {@code def.models().get(modelKey).params()} 取 {@code model/voice/format/sample_rate}
 * 参数。 modelKey 为 null 时取 provider 内第一个模型兜底。
 * </p>
 * <p>
 * <b>天花板</b>：当前使用同步 API（整句合成，一次性返回）。Qwen-Audio-TTS / CosyVoice 同时支持 WebSocket
 * 实时合成（{@code wss://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/api-ws/v1/inference}），
 * 后续可升级为 WebSocket 流式 API 以降低首音延迟。
 * </p>
 */
@Slf4j
public class DashScopeTtsProvider implements TtsProvider {

	/**
	 * 合成请求 connect 超时。 DashScope TTS 为同步整句合成，首字节可能数秒，此处只控制 TCP 握手阶段。
	 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/**
	 * 合成请求 read 超时。 DashScope 整句合成（Qwen-Audio-TTS）对长句可能需要 20-40 秒， 默认 60 秒留足余量； ponytail:
	 * 天花板——超长文本（数百字）可能仍超时，后续可拆句或切 WebSocket 流式合成。
	 */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

	/**
	 * 下载 OSS 预签名音频文件 read 超时。 mp3 通常 <100KB，OSS 内网下载快，30 秒足够； 超时一般是网络抖动。
	 */
	private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(30);

	/** params Map 中 DashScope 模型参数的 key */
	private static final String PARAM_MODEL = "model";

	private static final String PARAM_VOICE = "voice";

	private static final String PARAM_FORMAT = "format";

	private static final String PARAM_SAMPLE_RATE = "sampleRate";

	private static final String PARAM_VOLUME = "volume";

	private static final String PARAM_RATE = "rate";

	private static final String PARAM_PITCH = "pitch";

	private static final String PARAM_SEED = "seed";

	private static final String PARAM_INSTRUCTION = "instruction";

	private final TtsProviderDefinition def;

	/**
	 * 用于调用 DashScope TTS API（POST JSON）。 仅用于合成请求本身，不用于下载音频文件。 显式设置 connect/read 超时，避免
	 * RestClient 默认无超时配置导致 {@link io.netty.handler.timeout.ReadTimeoutException}。
	 */
	private final RestClient restClient;

	/**
	 * 用于下载 DashScope 返回的 OSS 预签名音频 URL。 ponytail: 必须用 JDK HttpClient 直接发
	 * {@link URI#create(String)}， 不能用 RestClient 的 {@code uri(String)}——后者会走
	 * {@code DefaultUriBuilderFactory} 对 URL 重新做组件编码，会把 OSS 预签名中的 {@code +} 当成空格处理，导致 OSS
	 * 服务端校验 {@code SignatureDoesNotMatch}。
	 */
	private final HttpClient downloadClient;

	public DashScopeTtsProvider(TtsProviderDefinition def) {
		this.def = def;
		// 合成 API：用 JDK HttpClient + JdkClientHttpRequestFactory，显式设置 read 超时
		HttpClient apiHttpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		ClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(apiHttpClient);
		((JdkClientHttpRequestFactory) requestFactory).setReadTimeout(READ_TIMEOUT);
		this.restClient = RestClient.builder().requestFactory(requestFactory).build();
		// 下载 OSS：独立 HttpClient，带 connect 超时；read 超时通过 request 级别设置
		this.downloadClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
	}

	@Override
	public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
		try {
			if (!def.hasApiKey()) {
				consumer.onError(new IllegalStateException("DashScope API Key 未配置"));
				return;
			}
			// dashscope 无默认端点，baseUrl 为带 WorkspaceId 的必填完整 URL（effectiveBaseUrl 返回 null
			// 表示必填）
			if (def.effectiveBaseUrl() == null) {
				consumer.onError(new IllegalStateException("DashScope BaseUrl 未配置"));
				return;
			}

			TtsModelDefinition modelDef = resolveModel(modelKey);
			if (modelDef == null) {
				consumer.onError(new IllegalStateException("未找到 TTS 模型: " + modelKey + "，请先在 provider 下添加模型"));
				return;
			}
			// 构造请求体
			Map<String, Object> body = buildRequestBody(request, modelDef);

			// 调用 TTS API 获取音频 URL
			@SuppressWarnings("unchecked")
			Map<String, Object> response = restClient.post()
				.uri(def.effectiveBaseUrl())
				.header("Authorization", "Bearer " + def.apiKey())
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.body(Map.class);

			if (response == null) {
				consumer.onError(new IllegalStateException("DashScope API 返回空响应"));
				return;
			}

			// 提取音频 URL
			String audioUrl = extractAudioUrl(response);
			if (audioUrl == null) {
				consumer.onError(new IllegalStateException("DashScope API 未返回音频 URL: " + response));
				return;
			}

			// 下载音频文件。 ponytail: 用 JDK HttpClient 直接 GET URI.create(audioUrl)，
			// 绕开 RestClient 的 DefaultUriBuilderFactory 重新编码，避免预签名 Signature 被破坏
			HttpResponse<byte[]> audioResp = downloadClient.send(
					HttpRequest.newBuilder().uri(URI.create(audioUrl)).timeout(DOWNLOAD_TIMEOUT).GET().build(),
					HttpResponse.BodyHandlers.ofByteArray());
			if (audioResp.statusCode() != 200) {
				consumer.onError(
						new IllegalStateException("下载音频文件失败: status=" + audioResp.statusCode() + ", url=" + audioUrl));
				return;
			}
			byte[] audioData = audioResp.body();
			if (audioData == null || audioData.length == 0) {
				consumer.onError(new IllegalStateException("下载音频文件为空: " + audioUrl));
				return;
			}

			// 推送音频数据
			consumer.onChunk(audioData);
			consumer.onComplete();
		}
		catch (Exception e) {
			log.error("[TTS] DashScope 合成失败: {}", e.getMessage(), e);
			consumer.onError(e);
		}
	}

	/**
	 * 解析模型定义：优先按 modelKey 查找，为 null 时取第一个模型兜底。
	 */
	private TtsModelDefinition resolveModel(String modelKey) {
		return ProviderParamUtils.resolveModel(def.models(), modelKey);
	}

	private Map<String, Object> buildRequestBody(TtsSynthesisRequest request, TtsModelDefinition modelDef) {
		// ponytail: 默认值对齐 Qwen-Audio-TTS（qwen-audio-3.0-tts-flash）官方示例。
		// 不同模型的默认音色不可混用，参考
		// https://help.aliyun.com/zh/model-studio/qwen-audio-tts-voice-list
		Map<String, Object> params = modelDef.params();
		String model = ProviderParamUtils.getParamString(params, PARAM_MODEL, "qwen-audio-3.0-tts-flash");
		String voice = ProviderParamUtils.getParamString(params, PARAM_VOICE, "longanhuan_v3.6");
		String format = ProviderParamUtils.getParamString(params, PARAM_FORMAT, "mp3");
		int sampleRate = ProviderParamUtils.getParamInt(params, PARAM_SAMPLE_RATE, 22050);

		// 新端点 /api/v1/services/audio/tts/SpeechSynthesizer 要求 voice/format/sample_rate
		// 全部内嵌在 input 内
		// （旧端点 text2audio/generation 是放在 parameters 里，但旧端点不支持 Qwen-Audio-TTS / CosyVoice
		// v2+）
		// volume/rate/pitch/seed/instruction 为可选参数，有值才传入避免覆盖 API 默认行为
		int volume = ProviderParamUtils.getParamInt(params, PARAM_VOLUME, 50);
		double rate = ProviderParamUtils.getParamDouble(params, PARAM_RATE, 1.0);
		double pitch = ProviderParamUtils.getParamDouble(params, PARAM_PITCH, 1.0);
		int seed = ProviderParamUtils.getParamInt(params, PARAM_SEED, 0);
		String instruction = ProviderParamUtils.getParamString(params, PARAM_INSTRUCTION, null);

		Map<String, Object> input = new HashMap<>(8 + (instruction != null ? 1 : 0));
		input.put("text", request.text());
		input.put("voice", voice);
		input.put("format", format);
		input.put("sample_rate", sampleRate);
		input.put("volume", volume);
		input.put("rate", rate);
		input.put("pitch", pitch);
		input.put("seed", seed);
		if (instruction != null) {
			input.put("instruction", instruction);
		}

		Map<String, Object> body = new HashMap<>(2);
		body.put("model", model);
		body.put("input", input);
		return body;
	}

	@SuppressWarnings("unchecked")
	private String extractAudioUrl(Map<String, Object> response) {
		Object output = response.get("output");
		if (!(output instanceof Map<?, ?> outputMap)) {
			return null;
		}
		Object audio = outputMap.get("audio");
		if (!(audio instanceof Map<?, ?> audioMap)) {
			return null;
		}
		Object url = audioMap.get("url");
		return url != null ? url.toString() : null;
	}

}
