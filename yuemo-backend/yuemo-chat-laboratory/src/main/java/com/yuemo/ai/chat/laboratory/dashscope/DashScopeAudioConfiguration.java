package com.yuemo.ai.chat.laboratory.dashscope;

import com.yuemo.ai.chat.domain.model.configuration.TtsSettings;
import com.yuemo.ai.chat.domain.port.gateway.TtsSettingsProvider;
import com.yuemo.ai.chat.laboratory.dashscope.api.DashScopeAudioTranscriptionApi;
import com.yuemo.ai.chat.laboratory.dashscope.audio.transcription.DashScopeAudioTranscriptionModel;
import com.yuemo.ai.chat.laboratory.dashscope.audio.transcription.DashScopeAudioTranscriptionOptions;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import lombok.extern.slf4j.Slf4j;

/**
 * DashScope 音频相关 Bean 配置（ASR 转录模型）。
 * <p>
 * 从 TTS 配置中读取 DashScope API Key，共享同一套认证凭据。TTS 未启用时仍可创建转录模型（API Key 可能来自任意 provider）， 但若所有
 * provider 均无 API Key 则跳过，转录功能不可用。
 * </p>
 *
 * @author yuemo
 */
@Slf4j
// @Configuration
// 暂时不使用，DashScopeAudioTranscriptionModel和 DashScopeAudioSpeechModel
// 他们并不遵守openai的规则，各自实现各自的api
// 这些 model也只是对自己的api进行一个封装，使用model来处理虽然和当前代码风格一致，但是底层依旧是每个提供商一个model无法
// 实现统一封装，硬抽离高层抽象只会丢失底层api的自己的特殊属性，如果每个api的属性都抽离到高层则高层类会无限膨胀，所以使用Model
// 的意义不大，反而增大代码难度。
// 直接裸调API 更方便直接，后期如果要统一风格再使用。
@Deprecated
public class DashScopeAudioConfiguration {

	/**
	 * DashScope 音频转录 API 客户端。
	 * <p>
	 * 从 TTS 配置的 providers 中扫描第一个 dashscope 类型 provider 的 apiKey， 用于 ASR 转录请求认证。
	 * </p>
	 */
	@Bean
	public DashScopeAudioTranscriptionApi dashScopeAudioTranscriptionApi(TtsSettingsProvider ttsSettingsProvider) {
		String apiKey = resolveApiKey(ttsSettingsProvider);
		// ponytail: 使用 RestClient.builder() / WebClient.builder() 默认构造，
		// 不绑定 LLM 流量审计拦截器（ASR 请求无需审计日志）。若后续需要审计，可注入 LlmHttpTrafficConfig。
		return DashScopeAudioTranscriptionApi.builder()
			.apiKey(apiKey != null ? (ApiKey) () -> apiKey : new NoopApiKey())
			.restClientBuilder(RestClient.builder())
			.webClientBuilder(WebClient.builder())
			.responseErrorHandler(RetryUtils.DEFAULT_RESPONSE_ERROR_HANDLER)
			.build();
	}

	/**
	 * DashScope 音频转录模型。
	 */
	@Bean
	public DashScopeAudioTranscriptionModel dashScopeAudioTranscriptionModel(DashScopeAudioTranscriptionApi api) {
		DashScopeAudioTranscriptionOptions defaultOptions = DashScopeAudioTranscriptionOptions.builder()
			.model(DashScopeAudioTranscriptionOptions.DEFAULT_MODEL)
			.build();
		return new DashScopeAudioTranscriptionModel(api, defaultOptions);
	}

	/**
	 * 从 TTS 配置中解析 DashScope API Key。
	 * <p>
	 * 扫描 providers 中第一个 dashscope 类型 provider 的 apiKey。
	 * </p>
	 */
	private static String resolveApiKey(TtsSettingsProvider ttsSettingsProvider) {
		try {
			TtsSettings settings = ttsSettingsProvider.load();
			if (settings == null || settings.providers() == null) {
				return null;
			}
			return settings.providers()
				.values()
				.stream()
				.filter(def -> "dashscope".equals(def.type()))
				.findFirst()
				.map(def -> def.apiKey())
				.filter(key -> key != null && !key.isBlank())
				.orElse(null);
		}
		catch (Exception e) {
			log.warn("[DASHSCOPE-AUDIO] 从 TTS 配置解析 API Key 失败: {}", e.getMessage());
			return null;
		}
	}

}