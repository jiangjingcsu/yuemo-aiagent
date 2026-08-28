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
package com.yuemo.ai.chat.laboratory.dashscope.audio.tts;

import java.util.List;
import java.util.Objects;

import com.yuemo.ai.chat.laboratory.dashscope.api.DashScopeAudioSpeechApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import org.springframework.ai.audio.tts.Speech;
import org.springframework.ai.audio.tts.TextToSpeechModel;
import org.springframework.ai.audio.tts.TextToSpeechOptions;
import org.springframework.ai.audio.tts.TextToSpeechPrompt;
import org.springframework.ai.audio.tts.TextToSpeechResponse;
import org.springframework.ai.audio.tts.TextToSpeechResponseMetadata;

/**
 * DashScope 语音合成（TTS）模型实现。
 * <p>
 * 实现 Spring AI {@link TextToSpeechModel} 接口，通过 {@link DashScopeAudioSpeechApi} 调用阿里百炼
 * SpeechSynthesizer 端点进行文本转语音。
 *
 * @author yingzi
 */
public class DashScopeAudioSpeechModel implements TextToSpeechModel {

	private static final Logger logger = LoggerFactory.getLogger(DashScopeAudioSpeechModel.class);

	private final DashScopeAudioSpeechApi audioSpeechApi;

	private final DashScopeAudioSpeechOptions defaultOptions;

	public DashScopeAudioSpeechModel(DashScopeAudioSpeechApi audioSpeechApi,
			DashScopeAudioSpeechOptions defaultOptions) {
		this.audioSpeechApi = Objects.requireNonNull(audioSpeechApi, "audioSpeechApi must not be null");
		this.defaultOptions = Objects.requireNonNull(defaultOptions, "defaultOptions must not be null");
	}

	@Override
	public TextToSpeechResponse call(TextToSpeechPrompt prompt) {
		Objects.requireNonNull(prompt, "prompt must not be null");

		String text = prompt.getInstructions().getText();
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("text must not be null or empty");
		}

		DashScopeAudioSpeechOptions mergedOptions = mergeOptions(prompt);

		logger.trace("Calling DashScope TTS with model: {}, voice: {}", mergedOptions.getModel(),
				mergedOptions.getVoice());
		byte[] audioBytes = this.audioSpeechApi.call(text, mergedOptions);

		if (audioBytes.length == 0) {
			logger.warn("No speech response returned for prompt: {}", prompt);
			return new TextToSpeechResponse(List.of(new Speech(new byte[0])));
		}

		Speech speech = new Speech(audioBytes);
		return new TextToSpeechResponse(List.of(speech), new TextToSpeechResponseMetadata());
	}

	@Override
	public Flux<TextToSpeechResponse> stream(TextToSpeechPrompt prompt) {
		// ponytail: DashScope SpeechSynthesizer 为同步 HTTP API，不支持流式返回。
		// 将完整响应包装为单元素 Flux 以对齐接口契约。
		return Flux.just(call(prompt));
	}

	@Override
	public DashScopeAudioSpeechOptions getOptions() {
		return this.defaultOptions;
	}

	/**
	 * 合并 prompt 运行时选项与默认选项。
	 * <p>
	 * 运行时显式指定的非 null 字段覆盖默认选项。
	 */
	private DashScopeAudioSpeechOptions mergeOptions(TextToSpeechPrompt prompt) {
		TextToSpeechOptions runtimeOptions = prompt.getOptions();
		if (runtimeOptions instanceof DashScopeAudioSpeechOptions dashScopeOptions) {
			return DashScopeAudioSpeechOptions.merge(dashScopeOptions, this.defaultOptions);
		}
		// ponytail: 如果运行时选项不是 DashScope 类型，仅将标准字段合并到默认选项
		if (runtimeOptions != null) {
			DashScopeAudioSpeechOptions.Builder builder = DashScopeAudioSpeechOptions.builder();
			// 复制默认选项
			copyToBuilder(this.defaultOptions, builder);
			// 覆盖运行时指定的标准字段
			if (runtimeOptions.getModel() != null)
				builder.model(runtimeOptions.getModel());
			if (runtimeOptions.getVoice() != null)
				builder.voice(runtimeOptions.getVoice());
			if (runtimeOptions.getFormat() != null)
				builder.format(runtimeOptions.getFormat());
			if (runtimeOptions.getSpeed() != null)
				builder.speed(runtimeOptions.getSpeed());
			return builder.build();
		}
		return this.defaultOptions;
	}

	private static void copyToBuilder(DashScopeAudioSpeechOptions src, DashScopeAudioSpeechOptions.Builder builder) {
		if (src.getModel() != null)
			builder.model(src.getModel());
		if (src.getVoice() != null)
			builder.voice(src.getVoice());
		if (src.getFormat() != null)
			builder.format(src.getFormat());
		if (src.getSpeed() != null)
			builder.speed(src.getSpeed());
		if (src.getSampleRate() != null)
			builder.sampleRate(src.getSampleRate());
		if (src.getRate() != null)
			builder.rate(src.getRate());
		if (src.getPitch() != null)
			builder.pitch(src.getPitch());
		if (src.getVolume() != null)
			builder.volume(src.getVolume());
		if (src.getTextType() != null)
			builder.textType(src.getTextType());
		if (src.getEnableSsml() != null)
			builder.enableSsml(src.getEnableSsml());
		if (src.getBitRate() != null)
			builder.bitRate(src.getBitRate());
		if (src.getSeed() != null)
			builder.seed(src.getSeed());
		if (src.getLanguageHints() != null)
			builder.languageHints(src.getLanguageHints());
		if (src.getInstruction() != null)
			builder.instruction(src.getInstruction());
		if (src.getPhonemeTimestampEnabled() != null)
			builder.phonemeTimestampEnabled(src.getPhonemeTimestampEnabled());
		if (src.getWordTimestampEnabled() != null)
			builder.wordTimestampEnabled(src.getWordTimestampEnabled());
		if (src.getEnableAigcTag() != null)
			builder.enableAigcTag(src.getEnableAigcTag());
		if (src.getAigcPropagator() != null)
			builder.aigcPropagator(src.getAigcPropagator());
		if (src.getAigcPropagateId() != null)
			builder.aigcPropagateId(src.getAigcPropagateId());
	}

	/**
	 * Returns a builder pre-populated with the current configuration for mutation.
	 */
	public Builder mutate() {
		return new Builder(this);
	}

	@Override
	public DashScopeAudioSpeechModel clone() {
		return this.mutate().build();
	}

	public static Builder builder() {
		return new Builder();
	}

	public static class Builder {

		private DashScopeAudioSpeechApi audioSpeechApi;

		private DashScopeAudioSpeechOptions defaultOptions = DashScopeAudioSpeechOptions.builder().build();

		private Builder() {
		}

		private Builder(DashScopeAudioSpeechModel model) {
			this.audioSpeechApi = model.audioSpeechApi;
			this.defaultOptions = model.defaultOptions;
		}

		public Builder audioSpeechApi(DashScopeAudioSpeechApi audioSpeechApi) {
			this.audioSpeechApi = audioSpeechApi;
			return this;
		}

		public Builder defaultOptions(DashScopeAudioSpeechOptions defaultOptions) {
			this.defaultOptions = defaultOptions;
			return this;
		}

		public DashScopeAudioSpeechModel build() {
			return new DashScopeAudioSpeechModel(this.audioSpeechApi, this.defaultOptions);
		}

	}

}