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

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * DashScope 语音识别 WebSocket 请求结构。
 * <p>
 * 从实验包 {@code WebSocketRequest} 精简而来，仅保留 ASR 识别链路用到的 header/payload/parameters 字段， 去掉 TTS
 * 的 voice/volume/rate/pitch 等无关项。
 * </p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DashScopeAsrRequest {

	@JsonProperty("header")
	private RequestHeader header;

	@JsonProperty("payload")
	private RequestPayload payload;

	public DashScopeAsrRequest(RequestHeader header, RequestPayload payload) {
		this.header = header;
		this.payload = payload;
	}

	public RequestHeader getHeader() {
		return header;
	}

	public RequestPayload getPayload() {
		return payload;
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private RequestHeader header;

		private RequestPayload payload;

		public Builder header(RequestHeader header) {
			this.header = header;
			return this;
		}

		public Builder payload(RequestPayload payload) {
			this.payload = payload;
			return this;
		}

		public DashScopeAsrRequest build() {
			return new DashScopeAsrRequest(this.header, this.payload);
		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public static class RequestHeader {

		@JsonProperty("action")
		private DashScopeAsrWebSocketClient.EventType action;

		@JsonProperty("task_id")
		private String taskId;

		@JsonProperty("streaming")
		private String streaming;

		public RequestHeader() {
		}

		public static Builder builder() {
			return new Builder();
		}

		public DashScopeAsrWebSocketClient.EventType getAction() {
			return action;
		}

		public void setAction(DashScopeAsrWebSocketClient.EventType action) {
			this.action = action;
		}

		public String getTaskId() {
			return taskId;
		}

		public void setTaskId(String taskId) {
			this.taskId = taskId;
		}

		public String getStreaming() {
			return streaming;
		}

		public void setStreaming(String streaming) {
			this.streaming = streaming;
		}

		public static class Builder {

			private final RequestHeader header;

			public Builder() {
				this.header = new RequestHeader();
			}

			public Builder action(DashScopeAsrWebSocketClient.EventType action) {
				this.header.action = action;
				return this;
			}

			public Builder taskId(String taskId) {
				this.header.taskId = taskId;
				return this;
			}

			public Builder streaming(String streaming) {
				this.header.streaming = streaming;
				return this;
			}

			public RequestHeader build() {
				return header;
			}

		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public static class RequestPayload {

		@JsonProperty("model")
		private String model;

		@JsonProperty("task_group")
		private String taskGroup;

		@JsonProperty("task")
		private String task;

		@JsonProperty("function")
		private String function;

		@JsonProperty("input")
		private RequestPayloadInput input;

		@JsonProperty("parameters")
		private RequestPayloadParameters parameters;

		@JsonProperty("resources")
		private List<DashScopeAsrOptions.Resource> resources;

		public RequestPayload() {
		}

		public static Builder builder() {
			return new Builder();
		}

		public String getModel() {
			return model;
		}

		public void setModel(String model) {
			this.model = model;
		}

		public String getTaskGroup() {
			return taskGroup;
		}

		public void setTaskGroup(String taskGroup) {
			this.taskGroup = taskGroup;
		}

		public String getTask() {
			return task;
		}

		public void setTask(String task) {
			this.task = task;
		}

		public String getFunction() {
			return function;
		}

		public void setFunction(String function) {
			this.function = function;
		}

		public RequestPayloadInput getInput() {
			return input;
		}

		public void setInput(RequestPayloadInput input) {
			this.input = input;
		}

		public RequestPayloadParameters getParameters() {
			return parameters;
		}

		public void setParameters(RequestPayloadParameters parameters) {
			this.parameters = parameters;
		}

		public List<DashScopeAsrOptions.Resource> getResources() {
			return resources;
		}

		public void setResources(List<DashScopeAsrOptions.Resource> resources) {
			this.resources = resources;
		}

		public static class Builder {

			private final RequestPayload payload;

			public Builder() {
				this.payload = new RequestPayload();
			}

			public Builder model(String model) {
				this.payload.model = model;
				return this;
			}

			public Builder taskGroup(String taskGroup) {
				this.payload.taskGroup = taskGroup;
				return this;
			}

			public Builder task(String task) {
				this.payload.task = task;
				return this;
			}

			public Builder function(String function) {
				this.payload.function = function;
				return this;
			}

			public Builder input(RequestPayloadInput input) {
				this.payload.input = input;
				return this;
			}

			public Builder parameters(RequestPayloadParameters parameters) {
				this.payload.parameters = parameters;
				return this;
			}

			public Builder resources(List<DashScopeAsrOptions.Resource> resources) {
				this.payload.resources = resources;
				return this;
			}

			public RequestPayload build() {
				return payload;
			}

		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public static class RequestPayloadInput {

		@JsonProperty("text")
		private String text;

		public RequestPayloadInput() {
		}

		public static Builder builder() {
			return new Builder();
		}

		public String getText() {
			return text;
		}

		public void setText(String text) {
			this.text = text;
		}

		public static class Builder {

			private final RequestPayloadInput input;

			public Builder() {
				this.input = new RequestPayloadInput();
			}

			public Builder text(String text) {
				this.input.text = text;
				return this;
			}

			public RequestPayloadInput build() {
				return input;
			}

		}

	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public static class RequestPayloadParameters {

		@JsonProperty("sample_rate")
		private Integer sampleRate;

		@JsonProperty("format")
		private String format;

		@JsonProperty("vocabulary_id")
		private String vocabularyId;

		@JsonProperty("source_language")
		private String sourceLanguage;

		@JsonProperty("transcription_enabled")
		private Boolean transcriptionEnabled;

		@JsonProperty("translation_enabled")
		private Boolean translationEnabled;

		@JsonProperty("translation_target_languages")
		private List<String> translationTargetLanguages;

		@JsonProperty("max_end_silence")
		private Integer maxEndSilence;

		@JsonProperty("multi_threshold_mode_enabled")
		private Boolean multiThresholdModeEnabled;

		@JsonProperty("punctuation_prediction_enabled")
		private Boolean punctuationPredictionEnabled;

		@JsonProperty("heartbeat")
		private Boolean heartbeat;

		@JsonProperty("inverse_text_normalization_enabled")
		private Boolean inverseTextNormalizationEnabled;

		@JsonProperty("disfluency_removal_enabled")
		private Boolean disfluencyRemovalEnabled;

		@JsonProperty("language_hints")
		private List<String> languageHints;

		public RequestPayloadParameters() {
		}

		public static Builder builder() {
			return new Builder();
		}

		public Integer getSampleRate() {
			return sampleRate;
		}

		public void setSampleRate(Integer sampleRate) {
			this.sampleRate = sampleRate;
		}

		public String getFormat() {
			return format;
		}

		public void setFormat(String format) {
			this.format = format;
		}

		public String getVocabularyId() {
			return vocabularyId;
		}

		public void setVocabularyId(String vocabularyId) {
			this.vocabularyId = vocabularyId;
		}

		public String getSourceLanguage() {
			return sourceLanguage;
		}

		public void setSourceLanguage(String sourceLanguage) {
			this.sourceLanguage = sourceLanguage;
		}

		public Boolean getTranscriptionEnabled() {
			return transcriptionEnabled;
		}

		public void setTranscriptionEnabled(Boolean transcriptionEnabled) {
			this.transcriptionEnabled = transcriptionEnabled;
		}

		public Boolean getTranslationEnabled() {
			return translationEnabled;
		}

		public void setTranslationEnabled(Boolean translationEnabled) {
			this.translationEnabled = translationEnabled;
		}

		public List<String> getTranslationTargetLanguages() {
			return translationTargetLanguages;
		}

		public void setTranslationTargetLanguages(List<String> translationTargetLanguages) {
			this.translationTargetLanguages = translationTargetLanguages;
		}

		public Integer getMaxEndSilence() {
			return maxEndSilence;
		}

		public void setMaxEndSilence(Integer maxEndSilence) {
			this.maxEndSilence = maxEndSilence;
		}

		public Boolean getMultiThresholdModeEnabled() {
			return multiThresholdModeEnabled;
		}

		public void setMultiThresholdModeEnabled(Boolean multiThresholdModeEnabled) {
			this.multiThresholdModeEnabled = multiThresholdModeEnabled;
		}

		public Boolean getPunctuationPredictionEnabled() {
			return punctuationPredictionEnabled;
		}

		public void setPunctuationPredictionEnabled(Boolean punctuationPredictionEnabled) {
			this.punctuationPredictionEnabled = punctuationPredictionEnabled;
		}

		public Boolean getHeartbeat() {
			return heartbeat;
		}

		public void setHeartbeat(Boolean heartbeat) {
			this.heartbeat = heartbeat;
		}

		public Boolean getInverseTextNormalizationEnabled() {
			return inverseTextNormalizationEnabled;
		}

		public void setInverseTextNormalizationEnabled(Boolean inverseTextNormalizationEnabled) {
			this.inverseTextNormalizationEnabled = inverseTextNormalizationEnabled;
		}

		public Boolean getDisfluencyRemovalEnabled() {
			return disfluencyRemovalEnabled;
		}

		public void setDisfluencyRemovalEnabled(Boolean disfluencyRemovalEnabled) {
			this.disfluencyRemovalEnabled = disfluencyRemovalEnabled;
		}

		public List<String> getLanguageHints() {
			return languageHints;
		}

		public void setLanguageHints(List<String> languageHints) {
			this.languageHints = languageHints;
		}

		public static class Builder {

			private final RequestPayloadParameters parameters;

			public Builder() {
				this.parameters = new RequestPayloadParameters();
			}

			public Builder sampleRate(Integer sampleRate) {
				this.parameters.sampleRate = sampleRate;
				return this;
			}

			public Builder format(String format) {
				this.parameters.format = format;
				return this;
			}

			public Builder vocabularyId(String vocabularyId) {
				this.parameters.vocabularyId = vocabularyId;
				return this;
			}

			public Builder sourceLanguage(String sourceLanguage) {
				this.parameters.sourceLanguage = sourceLanguage;
				return this;
			}

			public Builder transcriptionEnabled(Boolean transcriptionEnabled) {
				this.parameters.transcriptionEnabled = transcriptionEnabled;
				return this;
			}

			public Builder translationEnabled(Boolean translationEnabled) {
				this.parameters.translationEnabled = translationEnabled;
				return this;
			}

			public Builder translationTargetLanguages(List<String> translationTargetLanguages) {
				this.parameters.translationTargetLanguages = translationTargetLanguages;
				return this;
			}

			public Builder maxEndSilence(Integer maxEndSilence) {
				this.parameters.maxEndSilence = maxEndSilence;
				return this;
			}

			public Builder multiThresholdModeEnabled(Boolean multiThresholdModeEnabled) {
				this.parameters.multiThresholdModeEnabled = multiThresholdModeEnabled;
				return this;
			}

			public Builder punctuationPredictionEnabled(Boolean punctuationPredictionEnabled) {
				this.parameters.punctuationPredictionEnabled = punctuationPredictionEnabled;
				return this;
			}

			public Builder heartbeat(Boolean heartbeat) {
				this.parameters.heartbeat = heartbeat;
				return this;
			}

			public Builder inverseTextNormalizationEnabled(Boolean inverseTextNormalizationEnabled) {
				this.parameters.inverseTextNormalizationEnabled = inverseTextNormalizationEnabled;
				return this;
			}

			public Builder disfluencyRemovalEnabled(Boolean disfluencyRemovalEnabled) {
				this.parameters.disfluencyRemovalEnabled = disfluencyRemovalEnabled;
				return this;
			}

			public Builder languageHints(List<String> languageHints) {
				this.parameters.languageHints = languageHints;
				return this;
			}

			public RequestPayloadParameters build() {
				return parameters;
			}

		}

	}

}