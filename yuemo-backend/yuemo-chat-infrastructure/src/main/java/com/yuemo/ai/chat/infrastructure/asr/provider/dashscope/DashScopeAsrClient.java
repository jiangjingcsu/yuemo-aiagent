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
package com.yuemo.ai.chat.infrastructure.asr.provider.dashscope;

import java.nio.ByteBuffer;
import java.util.UUID;

import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrRequest.RequestHeader;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrRequest.RequestPayload;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrRequest.RequestPayloadInput;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrRequest.RequestPayloadParameters;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrWebSocketClient.EventType;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import reactor.core.publisher.Flux;

/**
 * DashScope 语音识别客户端（精简版入口）。
 * <p>
 * 从实验包 {@code DashScopeWebSocketAsrApi} 精简而来，仅保留 Paraformer / Fun-ASR / Gummy 的 WebSocket
 * run-task / binary / finish-task 识别协议，去掉 TTS 相关方法。
 * </p>
 */
public class DashScopeAsrClient {

	private final DashScopeAsrClientOptions clientOptions;

	private final ObjectMapper objectMapper;

	public DashScopeAsrClient(DashScopeAsrClientOptions options) {
		this.clientOptions = options != null ? options : DashScopeAsrClientOptions.builder().build();
		this.objectMapper = new JsonMapper();
	}

	public DashScopeAsrClientOptions getClientOptions() {
		return clientOptions;
	}

	/**
	 * 一次性识别：run-task → task-started → binary data → finish-task。
	 * @param binaryData 完整音频数据
	 * @param options 转录选项
	 * @return 识别文本 Flux
	 */
	public Flux<String> stream(ByteBuffer binaryData, DashScopeAsrOptions options) {
		String taskId = UUID.randomUUID().toString();
		DashScopeAsrRequest runTaskRequest = buildRunTaskRequest(taskId, options);
		DashScopeAsrRequest finishTaskRequest = buildFinishTaskRequest(taskId);

		try {
			String runTaskMessage = objectMapper.writeValueAsString(runTaskRequest);
			String finishTaskMessage = objectMapper.writeValueAsString(finishTaskRequest);
			DashScopeAsrWebSocketClient client = newDashScopeAsrWebSocketClient();
			return client.command(runTaskMessage, binaryData, finishTaskMessage);
		}
		catch (JacksonException e) {
			return Flux.error(new RuntimeException("Failed to create WebSocket ASR task", e));
		}
	}

	/**
	 * 流式识别：run-task → task-started → N * sendBinary(chunk) → finish-task。
	 * @param audioStream 音频分片流（如麦克风 PCM）
	 * @param options 转录选项
	 * @return 识别文本 Flux
	 */
	public Flux<String> stream(Flux<ByteBuffer> audioStream, DashScopeAsrOptions options) {
		String taskId = UUID.randomUUID().toString();
		DashScopeAsrRequest runTaskRequest = buildRunTaskRequest(taskId, options);
		DashScopeAsrRequest finishTaskRequest = buildFinishTaskRequest(taskId);

		try {
			String runTaskMessage = objectMapper.writeValueAsString(runTaskRequest);
			String finishTaskMessage = objectMapper.writeValueAsString(finishTaskRequest);
			DashScopeAsrWebSocketClient client = newDashScopeAsrWebSocketClient();
			return client.commandStreaming(runTaskMessage, finishTaskMessage, audioStream);
		}
		catch (JacksonException e) {
			return Flux.error(new RuntimeException("Failed to create WebSocket ASR streaming task", e));
		}
	}

	private DashScopeAsrWebSocketClient newDashScopeAsrWebSocketClient() {
		return new DashScopeAsrWebSocketClient(this.clientOptions);
	}

	private DashScopeAsrRequest buildRunTaskRequest(String taskId, DashScopeAsrOptions options) {
		RequestPayloadParameters parameters = RequestPayloadParameters.builder()
			.sampleRate(options.getSampleRate())
			.format(options.getFormat())
			.vocabularyId(options.getVocabularyId())
			.sourceLanguage(options.getSourceLanguage())
			.transcriptionEnabled(options.getTranscriptionEnabled())
			.translationEnabled(options.getTranslationEnabled())
			.translationTargetLanguages(options.getTranslationTargetLanguages())
			.maxEndSilence(options.getMaxEndSilence())
			.multiThresholdModeEnabled(options.getMultiThresholdModeEnabled())
			.punctuationPredictionEnabled(options.getPunctuationPredictionEnabled())
			.heartbeat(options.getHeartbeat())
			.inverseTextNormalizationEnabled(options.getInverseTextNormalizationEnabled())
			.disfluencyRemovalEnabled(options.getDisfluencyRemovalEnabled())
			.languageHints(options.getLanguageHints())
			.build();

		RequestHeader header = RequestHeader.builder()
			.action(EventType.RUN_TASK)
			.taskId(taskId)
			.streaming("duplex")
			.build();
		RequestPayload payload = RequestPayload.builder()
			.model(options.getModel())
			.task("asr")
			.function("recognition")
			.taskGroup("audio")
			.input(RequestPayloadInput.builder().build())
			.parameters(parameters)
			.resources(options.getResources())
			.build();
		return new DashScopeAsrRequest(header, payload);
	}

	private DashScopeAsrRequest buildFinishTaskRequest(String taskId) {
		RequestHeader header = RequestHeader.builder()
			.action(EventType.FINISH_TASK)
			.taskId(taskId)
			.streaming("duplex")
			.build();
		RequestPayload payload = RequestPayload.builder().input(RequestPayloadInput.builder().build()).build();
		return new DashScopeAsrRequest(header, payload);
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private DashScopeAsrClientOptions options;

		public Builder options(DashScopeAsrClientOptions options) {
			this.options = options;
			return this;
		}

		public DashScopeAsrClient build() {
			return new DashScopeAsrClient(options);
		}

	}

}