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

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * DashScope 语音识别（ASR）转录选项。
 * <p>
 * 从实验包 {@code DashScopeAudioTranscriptionOptions} 精简而来，仅保留 WebSocket 识别链路用到的字段， 去掉
 * TTS/翻译/多模态等无关项，且不再依赖 Spring AI 的 {@code AudioTranscriptionOptions} 接口。
 * </p>
 */
public class DashScopeAsrOptions {

	@JsonProperty("model")
	private String model;

	@JsonProperty("vocabulary_id")
	private String vocabularyId;

	@JsonProperty("sample_rate")
	private Integer sampleRate = 16000;

	@JsonProperty("format")
	private String format = "pcm";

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

	@JsonProperty("disfluency_removal_enabled")
	private Boolean disfluencyRemovalEnabled;

	@JsonProperty("language_hints")
	private List<String> languageHints;

	@JsonProperty("multi_threshold_mode_enabled")
	private Boolean multiThresholdModeEnabled;

	@JsonProperty("punctuation_prediction_enabled")
	private Boolean punctuationPredictionEnabled;

	@JsonProperty("heartbeat")
	private Boolean heartbeat;

	@JsonProperty("inverse_text_normalization_enabled")
	private Boolean inverseTextNormalizationEnabled;

	@JsonProperty("resources")
	private List<Resource> resources;

	public String getModel() {
		return model;
	}

	public void setModel(String model) {
		this.model = model;
	}

	public String getVocabularyId() {
		return vocabularyId;
	}

	public void setVocabularyId(String vocabularyId) {
		this.vocabularyId = vocabularyId;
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

	public List<Resource> getResources() {
		return resources;
	}

	public void setResources(List<Resource> resources) {
		this.resources = resources;
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private final DashScopeAsrOptions options;

		public Builder() {
			this.options = new DashScopeAsrOptions();
		}

		public Builder model(String model) {
			options.setModel(model);
			return this;
		}

		public Builder vocabularyId(String vocabularyId) {
			options.setVocabularyId(vocabularyId);
			return this;
		}

		public Builder sampleRate(Integer sampleRate) {
			options.setSampleRate(sampleRate);
			return this;
		}

		public Builder format(String format) {
			options.setFormat(format);
			return this;
		}

		public Builder sourceLanguage(String sourceLanguage) {
			options.setSourceLanguage(sourceLanguage);
			return this;
		}

		public Builder transcriptionEnabled(Boolean transcriptionEnabled) {
			options.setTranscriptionEnabled(transcriptionEnabled);
			return this;
		}

		public Builder translationEnabled(Boolean translationEnabled) {
			options.setTranslationEnabled(translationEnabled);
			return this;
		}

		public Builder translationTargetLanguages(List<String> translationTargetLanguages) {
			options.setTranslationTargetLanguages(translationTargetLanguages);
			return this;
		}

		public Builder maxEndSilence(Integer maxEndSilence) {
			options.setMaxEndSilence(maxEndSilence);
			return this;
		}

		public Builder disfluencyRemovalEnabled(Boolean disfluencyRemovalEnabled) {
			options.setDisfluencyRemovalEnabled(disfluencyRemovalEnabled);
			return this;
		}

		public Builder languageHints(List<String> languageHints) {
			options.setLanguageHints(languageHints);
			return this;
		}

		public Builder multiThresholdModeEnabled(Boolean multiThresholdModeEnabled) {
			options.setMultiThresholdModeEnabled(multiThresholdModeEnabled);
			return this;
		}

		public Builder punctuationPredictionEnabled(Boolean punctuationPredictionEnabled) {
			options.setPunctuationPredictionEnabled(punctuationPredictionEnabled);
			return this;
		}

		public Builder heartbeat(Boolean heartbeat) {
			options.setHeartbeat(heartbeat);
			return this;
		}

		public Builder inverseTextNormalizationEnabled(Boolean inverseTextNormalizationEnabled) {
			options.setInverseTextNormalizationEnabled(inverseTextNormalizationEnabled);
			return this;
		}

		public Builder resources(List<Resource> resources) {
			options.setResources(resources);
			return this;
		}

		public DashScopeAsrOptions build() {
			return this.options;
		}

	}

	public static class Resource {

		@JsonProperty("resource_id")
		private String resourceId;

		@JsonProperty("resource_type")
		private String resourceType;

		public String getResourceId() {
			return resourceId;
		}

		public void setResourceId(String resourceId) {
			this.resourceId = resourceId;
		}

		public String getResourceType() {
			return resourceType;
		}

		public void setResourceType(String resourceType) {
			this.resourceType = resourceType;
		}

	}

}