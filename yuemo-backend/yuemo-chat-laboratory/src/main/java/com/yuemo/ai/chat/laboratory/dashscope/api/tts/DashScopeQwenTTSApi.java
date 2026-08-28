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

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeAudioSpeechOptions;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSRequest;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeTTSApiSpec.DashScopeAudioTTSResponse;
import com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeAudioApiConstants;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import jakarta.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.model.NoopApiKey;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.Assert;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeApiConstants.ENABLED;
import static com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeApiConstants.HEADER_SSE;

/**
 * DashScope Qwen-TTS REST API 客户端。
 * <p>
 * 支持 Qwen-TTS 模型的同步调用（call）和流式（SSE）调用。
 *
 * @author spring-ai-alibaba
 */
public class DashScopeQwenTTSApi {

	private static final Logger log = LoggerFactory.getLogger(DashScopeQwenTTSApi.class);

	private final String baseUrl;

	private final ApiKey apiKey;

	@Nullable
	private final String workSpaceId;

	private final RestClient restClient;

	private final WebClient webClient;

	private final tools.jackson.databind.ObjectMapper objectMapper;

	public DashScopeQwenTTSApi(String baseUrl, ApiKey apiKey, @Nullable String workSpaceId,
			@Nullable HttpHeaders headers, RestClient.Builder restClientBuilder, WebClient.Builder webClientBuilder,
			ResponseErrorHandler responseErrorHandler) {
		this.baseUrl = baseUrl;
		this.apiKey = apiKey;
		this.workSpaceId = workSpaceId;

		Consumer<HttpHeaders> authHeaders = h -> {
			if (headers != null) {
				h.addAll(headers);
			}
			h.setContentType(MediaType.APPLICATION_JSON);
			if (!(apiKey instanceof NoopApiKey)) {
				h.setBearerAuth(apiKey.getValue());
			}
		};

		this.restClient = restClientBuilder.clone()
			.baseUrl(baseUrl)
			.defaultHeaders(authHeaders)
			.defaultStatusHandler(responseErrorHandler)
			.build();

		this.webClient = webClientBuilder.clone().baseUrl(baseUrl).defaultHeaders(authHeaders).build();

		this.objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.addModules(JacksonUtils.instantiateAvailableModules())
			.build();
	}

	/**
	 * 同步调用 TTS，返回完整音频响应。
	 */
	public DashScopeAudioTTSResponse call(String text, DashScopeAudioSpeechOptions options) {
		DashScopeAudioTTSRequest request = DashScopeAudioTTSRequest.builder()
			.model(options.getModel())
			.text(text)
			.voice(options.getVoice())
			.languageType(null)
			.stream(false)
			.instructions(options.getInstruction())
			.optimizeInstructions(null)
			.build();

		ResponseEntity<DashScopeAudioTTSResponse> response = restClient.post()
			.uri(DashScopeAudioApiConstants.MULTIMODAL_GENERATION)
			.body(request)
			.retrieve()
			.toEntity(DashScopeAudioTTSResponse.class);

		if (response.getStatusCode().is2xxSuccessful()) {
			return Objects.requireNonNull(response.getBody(), "DashScope Qwen TTS 响应体不可为空");
		}
		log.error("Qwen TTS API 调用失败: {}", response.getStatusCode());
		throw new RuntimeException("Qwen TTS API 调用失败: " + response.getStatusCode());
	}

	/**
	 * 流式调用 TTS，返回 SSE 音频响应流。
	 */
	public Flux<DashScopeAudioTTSResponse> stream(String text, DashScopeAudioSpeechOptions options) {
		DashScopeAudioTTSRequest request = DashScopeAudioTTSRequest.builder()
			.model(options.getModel())
			.text(text)
			.voice(options.getVoice())
			.languageType(null)
			.stream(true)
			.instructions(options.getInstruction())
			.optimizeInstructions(null)
			.build();

		Predicate<String> SSE_DONE_PREDICATE = "[DONE]"::equals;

		return webClient.post()
			.uri(DashScopeAudioApiConstants.MULTIMODAL_GENERATION)
			.headers(headers -> headers.add(HEADER_SSE, ENABLED))
			.body(Mono.just(request), DashScopeAudioTTSRequest.class)
			.retrieve()
			.bodyToFlux(String.class)
			.takeUntil(SSE_DONE_PREDICATE)
			.filter(SSE_DONE_PREDICATE.negate())
			.map(content -> {
				try {
					return objectMapper.readValue(content, DashScopeAudioTTSResponse.class);
				}
				catch (JacksonException e) {
					throw new RuntimeException("TTS 响应解析失败: " + content, e);
				}
			});
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		@Nullable
		private String baseUrl;

		@Nullable
		private ApiKey apiKey;

		@Nullable
		private String workSpaceId;

		@Nullable
		private HttpHeaders headers;

		@Nullable
		private RestClient.Builder restClientBuilder;

		@Nullable
		private WebClient.Builder webClientBuilder;

		@Nullable
		private ResponseErrorHandler responseErrorHandler;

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

		public Builder headers(HttpHeaders headers) {
			this.headers = headers;
			return this;
		}

		public Builder restClientBuilder(RestClient.Builder restClientBuilder) {
			this.restClientBuilder = restClientBuilder;
			return this;
		}

		public Builder webClientBuilder(WebClient.Builder webClientBuilder) {
			this.webClientBuilder = webClientBuilder;
			return this;
		}

		public Builder responseErrorHandler(ResponseErrorHandler responseErrorHandler) {
			this.responseErrorHandler = responseErrorHandler;
			return this;
		}

		public DashScopeQwenTTSApi build() {
			Assert.hasText(baseUrl, "baseUrl 不可为空");
			Assert.notNull(apiKey, "apiKey 必须设置");
			Assert.notNull(restClientBuilder, "restClientBuilder 不可为空");
			Assert.notNull(webClientBuilder, "webClientBuilder 不可为空");
			Assert.notNull(responseErrorHandler, "responseErrorHandler 不可为空");
			String baseUrl = Objects.requireNonNull(this.baseUrl, "baseUrl 不可为空");
			ApiKey apiKey = Objects.requireNonNull(this.apiKey, "apiKey 必须设置");
			RestClient.Builder restClientBuilder = Objects.requireNonNull(this.restClientBuilder,
					"restClientBuilder 不可为空");
			WebClient.Builder webClientBuilder = Objects.requireNonNull(this.webClientBuilder, "webClientBuilder 不可为空");
			ResponseErrorHandler responseErrorHandler = Objects.requireNonNull(this.responseErrorHandler,
					"responseErrorHandler 不可为空");
			return new DashScopeQwenTTSApi(baseUrl, apiKey, this.workSpaceId, this.headers, restClientBuilder,
					webClientBuilder, responseErrorHandler);
		}

	}

}