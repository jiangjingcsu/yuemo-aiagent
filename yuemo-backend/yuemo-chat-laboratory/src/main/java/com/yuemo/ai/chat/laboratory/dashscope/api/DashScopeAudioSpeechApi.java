/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.yuemo.ai.chat.laboratory.dashscope.api;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Base64;
import java.util.function.Consumer;

import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeAudioSpeechOptions;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSRequest;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSResponse;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSResponse.TTSAudio;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSResponse.TTSOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * DashScope 语音合成（TTS）API 封装。
 * <p>
 * 提供对 DashScope SpeechSynthesizer 端点的 HTTP 调用，支持同步合成（返回音频 URL 或 base64 数据）。
 *
 * @author yingzi
 */
public class DashScopeAudioSpeechApi {

	private static final Logger log = LoggerFactory.getLogger(DashScopeAudioSpeechApi.class);

	/** 默认 TTS 端点路径 */
	private static final String DEFAULT_TTS_URL = "/api/v1/services/audio/tts/SpeechSynthesizer";

	/** 下载 OSS 预签名音频文件超时 */
	private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(30);

	private final String baseUrl;

	private final RestClient restClient;

	/** 用于下载 OSS 预签名音频 URL（绕开 RestClient 的 URI 重新编码问题） */
	private final HttpClient downloadClient;

	public DashScopeAudioSpeechApi(String baseUrl, ApiKey apiKey, HttpHeaders headers,
			RestClient.Builder restClientBuilder) {
		this.baseUrl = baseUrl;

		Consumer<HttpHeaders> authHeaders = h -> {
			h.addAll(headers);
			if (!(apiKey instanceof NoopApiKey)) {
				h.setBearerAuth(apiKey.getValue());
			}
			h.add("Content-Type", "application/json");
		};

		this.restClient = restClientBuilder.clone().baseUrl(baseUrl).defaultHeaders(authHeaders).build();

		this.downloadClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	}

	/**
	 * 调用 DashScope SpeechSynthesizer 端点，返回音频字节数组。
	 * @param text 待合成文本
	 * @param options 合成选项
	 * @return 音频字节数组（mp3/wav/pcm 等格式由 options 指定）
	 */
	public byte[] call(String text, DashScopeAudioSpeechOptions options) {
		DashScopeAudioTTSRequest request = buildRequest(text, options);

		DashScopeAudioTTSResponse response = restClient.post()
			.uri(DEFAULT_TTS_URL)
			.body(request)
			.retrieve()
			.body(DashScopeAudioTTSResponse.class);

		if (response == null) {
			throw new RuntimeException("DashScope TTS API 返回空响应");
		}

		return extractAudio(response);
	}

	/**
	 * 构建 TTS 请求。
	 * <p>
	 * ponytail: 当前使用的 {@link DashScopeAudioTTSRequest} 不支持 format/sample_rate 等参数。
	 * 后续如需传入格式参数，需扩展 {@code DashScopeTTSApiSpec.TTSInput} 或改用 Map 请求体。
	 */
	private DashScopeAudioTTSRequest buildRequest(String text, DashScopeAudioSpeechOptions options) {
		return DashScopeAudioTTSRequest.builder()
			.model(options.getModel())
			.text(text)
			.voice(options.getVoice())
			.build();
	}

	/**
	 * 从响应中提取音频字节数组。
	 * <p>
	 * 优先使用 base64 数据，回退到下载 URL。
	 */
	private byte[] extractAudio(DashScopeAudioTTSResponse response) {
		TTSOutput output = response.getOutput();
		if (output == null) {
			throw new RuntimeException("DashScope TTS 响应中 output 为空");
		}

		TTSAudio audio = output.audio();
		if (audio == null) {
			throw new RuntimeException("DashScope TTS 响应中 audio 为空");
		}

		// 优先使用 base64 数据
		if (audio.data() != null && !audio.data().isEmpty()) {
			try {
				return Base64.getDecoder().decode(audio.data());
			}
			catch (IllegalArgumentException e) {
				log.warn("DashScope TTS base64 解码失败，尝试下载 URL: {}", e.getMessage());
			}
		}

		// 回退到下载 URL
		if (audio.url() != null && !audio.url().isEmpty()) {
			return downloadAudio(audio.url());
		}

		throw new RuntimeException("DashScope TTS 响应中无可用的音频数据（data 或 url）");
	}

	/**
	 * 下载 OSS 预签名音频 URL。
	 * <p>
	 * ponytail: 使用 JDK HttpClient 直接 GET URI.create(audioUrl)，绕开 RestClient 的
	 * DefaultUriBuilderFactory 重新编码，避免预签名 Signature 被破坏。
	 */
	private byte[] downloadAudio(String audioUrl) {
		return ApiUtils.downloadAudio(downloadClient, DOWNLOAD_TIMEOUT, audioUrl);
	}

}