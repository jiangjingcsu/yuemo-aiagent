package com.yuemo.ai.chat.infrastructure.tts.provider.baidu;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.net.URLEncoder;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.TtsModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.TtsProviderDefinition;
import com.yuemo.ai.chat.domain.port.tts.TtsAudioConsumer;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisRequest;
import com.yuemo.ai.chat.infrastructure.util.ProviderParamUtils;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 百度短文本在线合成 TTS Provider 实现。
 * <p>
 * 调用百度「短文本在线合成」REST API（{@code https://tsn.baidu.com/text2audio}），将文本合成为 mp3/wav/pcm 音频。
 * 与 DashScope 的差异：
 * </p>
 * <ul>
 * <li>鉴权：百度需要先用 API Key + Secret Key 调 OAuth 换取 access_token（30 天有效）， 由
 * {@link BaiduAccessTokenManager} 负责缓存与自动刷新；DashScope 直接用 API Key。</li>
 * <li>请求格式：百度用 form-urlencoded（非 JSON），且 tex 参数需 2 次 URLEncode；DashScope 用 JSON。</li>
 * <li>响应格式：百度成功时直接返回二进制音频（Content-Type: audio/*），失败时返回 JSON 错误； DashScope 返回
 * JSON 含音频 URL，需二次下载。</li>
 * </ul>
 * <p>
 * <b>多模型支持</b>：一个 provider 实例对应一个 {@link TtsProviderDefinition}（含多个
 * {@link TtsModelDefinition}）。{@link #synthesize} 时传入 modelKey， 从
 * {@code def.models().get(modelKey).params()} 取 {@code per/spd/pit/vol/aue} 参数。 modelKey 为 null 时取
 * provider 内第一个模型兜底。
 * </p>
 * <p>
 * <b>参数映射</b>（百度参数 ← provider/model）：
 * </p>
 * <table>
 * <tr><th>百度参数</th><th>来源</th><th>说明</th></tr>
 * <tr><td>tex</td><td>TtsSynthesisRequest.text</td><td>2 次 URLEncode</td></tr>
 * <tr><td>tok</td><td>access_token</td><td>OAuth 换取</td></tr>
 * <tr><td>cuid</td><td>apiKey</td><td>用户唯一标识</td></tr>
 * <tr><td>ctp</td><td>固定 "1"</td><td>web 端</td></tr>
 * <tr><td>lan</td><td>固定 "zh"</td><td>中英文混合</td></tr>
 * <tr><td>per</td><td>model.params.per</td><td>发音人 ID（如 "4117"）</td></tr>
 * <tr><td>aue</td><td>model.params.aue 映射</td><td>mp3→3, pcm→4, pcm8k→5, wav→6</td></tr>
 * <tr><td>spd/pit/vol</td><td>model.params.spd/pit/vol</td><td>语速/音调/音量 0-15</td></tr>
 * <tr><td>audio_ctrl</td><td>model.params.audioCtrl</td><td>JSON 字符串（采样率/AIGC 标识）</td></tr>
 * <tr><td>text_ctrl</td><td>model.params.textCtrl</td><td>JSON 字符串（情感 emo）</td></tr>
 * <tr><td>secretKey</td><td>provider.extra.secretKey</td><td>OAuth 换 token 用（provider 级别）</td></tr>
 * </table>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["synthesize(request, modelKey, consumer)"] --> B{"apiKey + secretKey 已配置?"}
 *     B -- 否 --> C["consumer.onError"]
 *     B -- 是 --> D["resolveModel(modelKey)"]
 *     D --> E["accessTokenManager.getAccessToken()"]
 *     E --> F["构造 form-urlencoded body（tex 2次编码）"]
 *     F --> G["POST text2audio"]
 *     G --> H{"Content-Type 以 audio 开头?"}
 *     H -- 是 --> I["consumer.onChunk + onComplete"]
 *     H -- 否 --> J["解析 JSON 错误 → consumer.onError"]
 * ```
 * @formatter:on
 */
@Slf4j
public class BaiduTtsProvider implements TtsProvider {

	/** 合成请求 connect 超时 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** 合成请求 read 超时（短文本合成通常 <5 秒，30 秒留足余量） */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

	/** provider extra Map 中百度 OAuth 用的 secretKey 的 key */
	private static final String EXTRA_SECRET_KEY = "secretKey";

	/** model params Map 中百度可选参数的 key */
	private static final String PARAM_PER = "per";

	private static final String PARAM_SPD = "spd";

	private static final String PARAM_PIT = "pit";

	private static final String PARAM_VOL = "vol";

	private static final String PARAM_AUE = "aue";

	private static final String PARAM_AUDIO_CTRL = "audioCtrl";

	private static final String PARAM_TEXT_CTRL = "textCtrl";

	private final TtsProviderDefinition def;

	private final ObjectMapper objectMapper;

	private final BaiduAccessTokenManager tokenManager;

	private final HttpClient httpClient;

	public BaiduTtsProvider(TtsProviderDefinition def, ObjectMapper objectMapper) {
		this.def = def;
		this.objectMapper = objectMapper;
		this.tokenManager = new BaiduAccessTokenManager(def.apiKey(), getSecretKey());
		this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
	}

	@Override
	public void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer) {
		try {
			if (!def.hasApiKey()) {
				consumer.onError(new IllegalStateException("百度 API Key 未配置"));
				return;
			}
			String secretKey = getSecretKey();
			if (secretKey == null || secretKey.isBlank()) {
				consumer.onError(new IllegalStateException("百度 Secret Key 未配置（需在 provider extra.secretKey 中设置）"));
				return;
			}

			TtsModelDefinition modelDef = resolveModel(modelKey);
			if (modelDef == null) {
				consumer.onError(new IllegalStateException("未找到 TTS 模型: " + modelKey + "，请先在 provider 下添加模型"));
				return;
			}

			// 获取 access_token
			String accessToken = tokenManager.getAccessToken();

			// 构造 form-urlencoded body
			String formBody = buildFormBody(request.text(), accessToken, modelDef.params());

			// POST 到 text2audio 端点（baseUrl 留空时由领域模型按 type 使用默认端点）
			String apiUrl = def.effectiveBaseUrl();
			HttpRequest httpRequest = HttpRequest.newBuilder()
				.uri(URI.create(apiUrl))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.timeout(READ_TIMEOUT)
				.POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
				.build();

			HttpResponse<byte[]> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
			String contentType = response.headers().firstValue("Content-Type").orElse("");
			byte[] body = response.body();

			// 百度约定：成功时 Content-Type 以 "audio" 开头，失败时为 application/json
			if (contentType.startsWith("audio")) {
				if (body == null || body.length == 0) {
					consumer.onError(new IllegalStateException("百度 TTS 返回空音频"));
					return;
				}
				consumer.onChunk(body);
				consumer.onComplete();
			}
			else {
				// 失败：body 是 JSON 错误，如 {"err_no":500,"err_msg":"...","sn":"..."}
				String errorJson = body != null ? new String(body, StandardCharsets.UTF_8) : "(空响应)";
				consumer.onError(new IllegalStateException("百度 TTS 合成失败: " + errorJson));
			}
		}
		catch (Exception e) {
			log.error("[TTS] 百度合成失败: {}", e.getMessage(), e);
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
	 * 构造 form-urlencoded 请求体。
	 * <p>
	 * 百度约定 tex 参数需 2 次 URLEncode（兼容特殊字符），其他参数 1 次 URLEncode 即可。 此处手动构造 body 字符串以精确控制编码次数。
	 * </p>
	 * @param text 待合成文本
	 * @param accessToken OAuth 换取的 access_token
	 * @param params 模型参数（per/spd/pit/vol/aue/audioCtrl/textCtrl）
	 */
	private String buildFormBody(String text, String accessToken, Map<String, Object> params) {
		// tex 2 次 URLEncode
		String texOnce = URLEncoder.encode(text, StandardCharsets.UTF_8);
		String texTwice = URLEncoder.encode(texOnce, StandardCharsets.UTF_8);

		StringBuilder sb = new StringBuilder(256);
		sb.append("tex=").append(texTwice);
		sb.append("&tok=").append(URLEncoder.encode(accessToken, StandardCharsets.UTF_8));
		// cuid 用 apiKey 作为用户唯一标识
		sb.append("&cuid=").append(URLEncoder.encode(def.apiKey(), StandardCharsets.UTF_8));
		sb.append("&ctp=1");
		sb.append("&lan=zh");

		// aue：从 params.aue 取（默认 3=mp3）
		String aue = ProviderParamUtils.getParamString(params, PARAM_AUE, "3");
		sb.append("&aue=").append(aue);

		// per：发音人 ID
		String per = ProviderParamUtils.getParamString(params, PARAM_PER, null);
		if (per != null) {
			sb.append("&per=").append(per);
		}

		// spd/pit/vol：从 params 取
		String spd = ProviderParamUtils.getParamString(params, PARAM_SPD, null);
		if (spd != null) {
			sb.append("&spd=").append(spd);
		}
		String pit = ProviderParamUtils.getParamString(params, PARAM_PIT, null);
		if (pit != null) {
			sb.append("&pit=").append(pit);
		}
		String vol = ProviderParamUtils.getParamString(params, PARAM_VOL, null);
		if (vol != null) {
			sb.append("&vol=").append(vol);
		}

		// audio_ctrl / text_ctrl：JSON 字符串，需 URLEncode
		String audioCtrl = toJsonString(params.get(PARAM_AUDIO_CTRL));
		if (audioCtrl != null) {
			sb.append("&audio_ctrl=").append(URLEncoder.encode(audioCtrl, StandardCharsets.UTF_8));
		}
		String textCtrl = toJsonString(params.get(PARAM_TEXT_CTRL));
		if (textCtrl != null) {
			sb.append("&text_ctrl=").append(URLEncoder.encode(textCtrl, StandardCharsets.UTF_8));
		}

		return sb.toString();
	}

	/** 从 provider extra 取 secretKey */
	private String getSecretKey() {
		Object val = def.extra().get(EXTRA_SECRET_KEY);
		return val == null ? null : val.toString();
	}

	/**
	 * 将 params 中的值转为 JSON 字符串。
	 * <p>
	 * audio_ctrl / text_ctrl 百度要求传 JSON 字符串。用户在 params 中可能传 String（已是 JSON）或 Map（Jackson
	 * 反序列化的 LinkedHashMap），本方法统一转为 JSON 字符串。
	 * </p>
	 */
	private String toJsonString(Object val) {
		if (val == null) {
			return null;
		}
		if (val instanceof String s) {
			return s.isBlank() ? null : s;
		}
		try {
			return objectMapper.writeValueAsString(val);
		}
		catch (Exception e) {
			log.warn("[TTS-Baidu] 序列化 params 值为 JSON 失败，降级为 toString: {}", e.getMessage());
			return val.toString();
		}
	}

}
