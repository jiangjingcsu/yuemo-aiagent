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
import java.util.UUID;

import com.yuemo.ai.chat.laboratory.dashscope.audio.DashScopeWebSocketClient;
import com.yuemo.ai.chat.laboratory.dashscope.audio.DashScopeWebSocketClient.EventType;
import com.yuemo.ai.chat.laboratory.dashscope.audio.WebSocketRequest;
import com.yuemo.ai.chat.laboratory.dashscope.audio.tts.DashScopeAudioSpeechOptions;
import com.yuemo.ai.chat.laboratory.dashscope.common.DashScopeAudioApiConstants;
import com.yuemo.ai.chat.laboratory.dashscope.protocol.DashScopeWebSocketClientOptions;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import jakarta.annotation.Nullable;
import org.springframework.ai.model.ApiKey;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.util.Assert;
import reactor.core.publisher.Flux;

/**
 * DashScope WebSocket TTS API，支持 Sambert 和 CosyVoice 模型。
 * <p>
 * 使用 run-task / continue-task / finish-task 协议。
 *
 * @author spring-ai-alibaba
 */
public class DashScopeWebSocketTTSApi {

	private final String websocketUrl;

	@Nullable
	private final ApiKey apiKey;

	@Nullable
	private final String workSpaceId;

	private final DashScopeWebSocketClientOptions clientOptions;

	private final tools.jackson.databind.ObjectMapper objectMapper;

	public DashScopeWebSocketTTSApi(String websocketUrl, @Nullable ApiKey apiKey, @Nullable String workSpaceId,
			@Nullable DashScopeWebSocketClientOptions options) {
		this.websocketUrl = websocketUrl;
		this.apiKey = apiKey;
		this.workSpaceId = workSpaceId;
		this.clientOptions = options != null ? options
				: DashScopeWebSocketClientOptions.builder()
					.apiKey(apiKey != null ? apiKey.getValue() : null)
					.workSpaceId(workSpaceId)
					.url(websocketUrl)
					.build();
		this.objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.addModules(JacksonUtils.instantiateAvailableModules())
			.build();
	}

	/**
	 * 每次调用创建新 WebSocket 客户端以确保线程安全。
	 */
	private DashScopeWebSocketClient newWebSocketClient() {
		return new DashScopeWebSocketClient(this.clientOptions);
	}

	/**
	 * 使用单条文本输入创建 WebSocket TTS 任务。
	 * <p>
	 * CosyVoice：run-task（无文本）-> continue-task（文本）-> finish-task Sambert：run-task（带文本）
	 */
	public Flux<ByteBuffer> stream(String text, DashScopeAudioSpeechOptions options) {
		boolean isCosyVoiceModel = DashScopeAudioApiConstants.COSY_VOICE_MODEL_LIST.contains(options.getModel());

		String taskId = UUID.randomUUID().toString();
		String streamingMode = isCosyVoiceModel ? "duplex" : "output";

		WebSocketRequest runTaskRequest = buildRunTaskRequest(taskId, streamingMode, options,
				isCosyVoiceModel ? null : text);
		WebSocketRequest finishTaskRequest = buildFinishTaskRequest(taskId, streamingMode);

		try {
			String runTaskMessage = objectMapper.writeValueAsString(runTaskRequest);
			String finishTaskMessage = objectMapper.writeValueAsString(finishTaskRequest);
			DashScopeWebSocketClient client = newWebSocketClient();

			if (isCosyVoiceModel) {
				WebSocketRequest continueTaskRequest = buildContinueTaskRequest(taskId, streamingMode, text);
				String continueTaskMessage = objectMapper.writeValueAsString(continueTaskRequest);
				return client.command(runTaskMessage, continueTaskMessage, finishTaskMessage);
			}
			else {
				return client.command(runTaskMessage);
			}
		}
		catch (JacksonException e) {
			throw new RuntimeException(e);
		}
	}

	/**
	 * 使用流式文本输入创建 WebSocket TTS 任务（仅 CosyVoice）。
	 * <p>
	 * 协议：run-task（无文本）→ task-started → N * continue-task（文本块）→ finish-task。 textStream
	 * 中的每个元素作为单独的 continue-task 消息发送。
	 * @param textStream 流式文本输入
	 * @param options TTS 选项
	 * @return 二进制音频数据 Flux
	 */
	public Flux<ByteBuffer> streamWithStreamingInput(Flux<String> textStream, DashScopeAudioSpeechOptions options) {
		if (!DashScopeAudioApiConstants.COSY_VOICE_MODEL_LIST.contains(options.getModel())) {
			throw new IllegalArgumentException("流式文本输入仅支持 CosyVoice 模型，当前: " + options.getModel());
		}

		String taskId = UUID.randomUUID().toString();
		String streamingMode = "duplex";

		WebSocketRequest runTaskRequest = buildRunTaskRequest(taskId, streamingMode, options, null);
		WebSocketRequest continueTaskTemplate = buildContinueTaskRequest(taskId, streamingMode, null);
		WebSocketRequest finishTaskRequest = buildFinishTaskRequest(taskId, streamingMode);

		try {
			String runTaskMessage = objectMapper.writeValueAsString(runTaskRequest);
			String continueTaskTemplateMessage = objectMapper.writeValueAsString(continueTaskTemplate);
			String finishTaskMessage = objectMapper.writeValueAsString(finishTaskRequest);
			DashScopeWebSocketClient client = newWebSocketClient();

			return client.commandStreaming(runTaskMessage, continueTaskTemplateMessage, finishTaskMessage, textStream);
		}
		catch (JacksonException e) {
			throw new RuntimeException(e);
		}
	}

	private WebSocketRequest buildRunTaskRequest(String taskId, String streamingMode,
			DashScopeAudioSpeechOptions options, @Nullable String text) {
		return WebSocketRequest.builder()
			.header(WebSocketRequest.RequestHeader.builder()
				.action(EventType.RUN_TASK)
				.taskId(taskId)
				.streaming(streamingMode)
				.build())
			.payload(WebSocketRequest.RequestPayload.builder()
				.model(options.getModel())
				.taskGroup("audio")
				.task("tts")
				.function("SpeechSynthesizer")
				.input(WebSocketRequest.RequestPayloadInput.builder().text(text).build())
				.parameters(WebSocketRequest.RequestPayloadParameters.speechOptionsConvertReq(options))
				.build())
			.build();
	}

	private WebSocketRequest buildContinueTaskRequest(String taskId, String streamingMode, @Nullable String text) {
		return WebSocketRequest.builder()
			.header(WebSocketRequest.RequestHeader.builder()
				.action(EventType.CONTINUE_TASK)
				.taskId(taskId)
				.streaming(streamingMode)
				.build())
			.payload(WebSocketRequest.RequestPayload.builder()
				.input(WebSocketRequest.RequestPayloadInput.builder().text(text).build())
				.build())
			.build();
	}

	private WebSocketRequest buildFinishTaskRequest(String taskId, String streamingMode) {
		return WebSocketRequest.builder()
			.header(WebSocketRequest.RequestHeader.builder()
				.action(EventType.FINISH_TASK)
				.taskId(taskId)
				.streaming(streamingMode)
				.build())
			.payload(WebSocketRequest.RequestPayload.builder()
				.input(WebSocketRequest.RequestPayloadInput.builder().build())
				.build())
			.build();
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private String websocketUrl = DashScopeAudioApiConstants.DEFAULT_WEBSOCKET_URL;

		@Nullable
		private ApiKey apiKey;

		@Nullable
		private String workSpaceId;

		@Nullable
		private DashScopeWebSocketClientOptions options;

		public Builder websocketUrl(String websocketUrl) {
			this.websocketUrl = websocketUrl;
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

		public Builder options(@Nullable DashScopeWebSocketClientOptions options) {
			this.options = options;
			return this;
		}

		public DashScopeWebSocketTTSApi build() {
			Assert.isTrue(this.options != null || this.apiKey != null, "options 未提供时必须设置 apiKey");
			if (options == null && apiKey != null) {
				options = DashScopeWebSocketClientOptions.builder()
					.apiKey(apiKey.getValue())
					.workSpaceId(workSpaceId)
					.url(websocketUrl)
					.build();
			}
			return new DashScopeWebSocketTTSApi(websocketUrl, this.apiKey, this.workSpaceId, this.options);
		}

	}

}