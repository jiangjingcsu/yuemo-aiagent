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
package com.yuemo.ai.chat.laboratory.dashscope.api.tts;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Objects;

import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeAudioSpeechOptions;
import com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeAudioApiConstants;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import jakarta.annotation.Nullable;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.util.Assert;
import reactor.core.publisher.Flux;

/**
 * DashScope Qwen TTS Realtime API（append/commit WebSocket 协议）。
 *
 * @author spring-ai-alibaba
 */
public class DashScopeQwenTTSRealtimeApi {

	private final String baseUrl;

	private final ApiKey apiKey;

	@Nullable
	private final String workSpaceId;

	private final tools.jackson.databind.ObjectMapper objectMapper;

	public DashScopeQwenTTSRealtimeApi(String baseUrl, ApiKey apiKey, @Nullable String workSpaceId) {
		this.baseUrl = baseUrl;
		this.apiKey = apiKey;
		this.workSpaceId = workSpaceId;
		this.objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.addModules(JacksonUtils.instantiateAvailableModules())
			.build();
	}

	/**
	 * 单条文本流式 TTS。协议：connect -> append -> commit -> finish。
	 */
	public Flux<ByteBuffer> stream(String text, DashScopeAudioSpeechOptions options) {
		String url = buildUrl(options.getModel());
		QwenTTSRealtimeWebSocketClient client = new QwenTTSRealtimeWebSocketClient(url,
				apiKey instanceof NoopApiKey ? "" : apiKey.getValue(), workSpaceId, Collections.emptyMap(),
				objectMapper);
		return client.stream(text).doOnComplete(client::close).doOnError(e -> client.close());
	}

	/**
	 * 流式文本输入 TTS。协议：connect -> append -> commit -> finish。
	 */
	public Flux<ByteBuffer> stream(Flux<String> textStream, DashScopeAudioSpeechOptions options) {
		String url = buildUrl(options.getModel());
		QwenTTSRealtimeWebSocketClient client = new QwenTTSRealtimeWebSocketClient(url,
				apiKey instanceof NoopApiKey ? "" : apiKey.getValue(), workSpaceId, Collections.emptyMap(),
				objectMapper);
		return client.stream(textStream).doOnComplete(client::close).doOnError(e -> client.close());
	}

	private String buildUrl(@Nullable String model) {
		String base = baseUrl != null ? baseUrl : DashScopeAudioApiConstants.QWEN_TTS_REALTIME_WEBSOCKET_URL;
		String resolvedModel = model != null ? model : DashScopeAudioSpeechOptions.DEFAULT_MODEL;
		return base + "?model=" + resolvedModel;
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private String baseUrl = DashScopeAudioApiConstants.QWEN_TTS_REALTIME_WEBSOCKET_URL;

		@Nullable
		private ApiKey apiKey;

		@Nullable
		private String workSpaceId;

		public Builder baseUrl(String baseUrl) {
			this.baseUrl = baseUrl;
			return this;
		}

		public Builder apiKey(ApiKey apiKey) {
			this.apiKey = apiKey;
			return this;
		}

		public Builder workSpaceId(@Nullable String workSpaceId) {
			this.workSpaceId = workSpaceId;
			return this;
		}

		public DashScopeQwenTTSRealtimeApi build() {
			Assert.notNull(apiKey, "apiKey 必须设置");
			ApiKey apiKey = Objects.requireNonNull(this.apiKey, "apiKey 必须设置");
			return new DashScopeQwenTTSRealtimeApi(baseUrl, apiKey, workSpaceId);
		}

	}

}