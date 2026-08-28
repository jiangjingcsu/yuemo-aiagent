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

import com.yuemo.ai.chat.laboratory.dashscope.spec.DashScopeModel;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.audio.tts.TextToSpeechOptions;

/**
 * DashScope 语音合成（TTS）选项。
 * <p>
 * 实现 {@link TextToSpeechOptions} 接口，与 Spring AI TTS 模型抽象对齐。
 *
 * @author yingzi
 */
public class DashScopeAudioSpeechOptions implements TextToSpeechOptions {

	/** 默认 TTS 模型。 */
	public static final String DEFAULT_MODEL = DashScopeModel.AudioModel.SAMBERT_ZHICHU_V1.getValue();

	// ==================== Spring AI 标准字段 ====================

	private @Nullable String model;

	private @Nullable String voice;

	@Nullable private String format;

	@Nullable private Double speed;

	// ==================== DashScope 扩展字段 ====================

	private @Nullable Integer sampleRate;

	private @Nullable Float rate;

	private @Nullable Float pitch;

	private @Nullable Integer volume;

	private @Nullable String textType;

	private @Nullable Boolean enableSsml;

	private @Nullable Integer bitRate;

	private @Nullable Integer seed;

	private @Nullable List<String> languageHints;

	private @Nullable String instruction;

	private @Nullable Boolean phonemeTimestampEnabled;

	private @Nullable Boolean wordTimestampEnabled;

	private @Nullable Boolean enableAigcTag;

	private @Nullable String aigcPropagator;

	private @Nullable String aigcPropagateId;

	// ==================== Spring AI 标准接口实现 ====================

	@Override
	@Nullable public String getModel() {
		return model;
	}

	@Override
	@Nullable public String getVoice() {
		return voice;
	}

	@Override
	@Nullable public String getFormat() {
		return format;
	}

	@Override
	@Nullable public Double getSpeed() {
		return speed;
	}

	// ==================== DashScope 扩展字段 getter/setter ====================

	@Nullable public Integer getSampleRate() {
		return sampleRate;
	}

	public void setSampleRate(@Nullable Integer sampleRate) {
		this.sampleRate = sampleRate;
	}

	@Nullable public Float getRate() {
		return rate;
	}

	public void setRate(@Nullable Float rate) {
		this.rate = rate;
	}

	@Nullable public Float getPitch() {
		return pitch;
	}

	public void setPitch(@Nullable Float pitch) {
		this.pitch = pitch;
	}

	@Nullable public Integer getVolume() {
		return volume;
	}

	public void setVolume(@Nullable Integer volume) {
		this.volume = volume;
	}

	@Nullable public String getTextType() {
		return textType;
	}

	public void setTextType(@Nullable String textType) {
		this.textType = textType;
	}

	@Nullable public Boolean getEnableSsml() {
		return enableSsml;
	}

	public void setEnableSsml(@Nullable Boolean enableSsml) {
		this.enableSsml = enableSsml;
	}

	@Nullable public Integer getBitRate() {
		return bitRate;
	}

	public void setBitRate(@Nullable Integer bitRate) {
		this.bitRate = bitRate;
	}

	@Nullable public Integer getSeed() {
		return seed;
	}

	public void setSeed(@Nullable Integer seed) {
		this.seed = seed;
	}

	@Nullable public List<String> getLanguageHints() {
		return languageHints;
	}

	public void setLanguageHints(@Nullable List<String> languageHints) {
		this.languageHints = languageHints;
	}

	@Nullable public String getInstruction() {
		return instruction;
	}

	public void setInstruction(@Nullable String instruction) {
		this.instruction = instruction;
	}

	@Nullable public Boolean getPhonemeTimestampEnabled() {
		return phonemeTimestampEnabled;
	}

	public void setPhonemeTimestampEnabled(@Nullable Boolean phonemeTimestampEnabled) {
		this.phonemeTimestampEnabled = phonemeTimestampEnabled;
	}

	@Nullable public Boolean getWordTimestampEnabled() {
		return wordTimestampEnabled;
	}

	public void setWordTimestampEnabled(@Nullable Boolean wordTimestampEnabled) {
		this.wordTimestampEnabled = wordTimestampEnabled;
	}

	@Nullable public Boolean getEnableAigcTag() {
		return enableAigcTag;
	}

	public void setEnableAigcTag(@Nullable Boolean enableAigcTag) {
		this.enableAigcTag = enableAigcTag;
	}

	@Nullable public String getAigcPropagator() {
		return aigcPropagator;
	}

	public void setAigcPropagator(@Nullable String aigcPropagator) {
		this.aigcPropagator = aigcPropagator;
	}

	@Nullable public String getAigcPropagateId() {
		return aigcPropagateId;
	}

	public void setAigcPropagateId(@Nullable String aigcPropagateId) {
		this.aigcPropagateId = aigcPropagateId;
	}

	public static Builder builder() {
		return new Builder();
	}

	/**
	 * 将 {@code src} 中非 null 字段覆盖到 {@code dst}，返回新实例。
	 */
	static DashScopeAudioSpeechOptions merge(@Nullable DashScopeAudioSpeechOptions src,
			DashScopeAudioSpeechOptions dst) {
		if (src == null) {
			return dst;
		}
		Builder builder = builder();
		// 从 dst 复制所有值
		copyTo(dst, builder);
		// 用 src 的非 null 值覆盖
		copyNonNullTo(src, builder);
		return builder.build();
	}

	private static void copyTo(DashScopeAudioSpeechOptions src, Builder builder) {
		if (src.model != null)
			builder.model(src.model);
		if (src.voice != null)
			builder.voice(src.voice);
		if (src.format != null)
			builder.format(src.format);
		if (src.speed != null)
			builder.speed(src.speed);
		if (src.sampleRate != null)
			builder.sampleRate(src.sampleRate);
		if (src.rate != null)
			builder.rate(src.rate);
		if (src.pitch != null)
			builder.pitch(src.pitch);
		if (src.volume != null)
			builder.volume(src.volume);
		if (src.textType != null)
			builder.textType(src.textType);
		if (src.enableSsml != null)
			builder.enableSsml(src.enableSsml);
		if (src.bitRate != null)
			builder.bitRate(src.bitRate);
		if (src.seed != null)
			builder.seed(src.seed);
		if (src.languageHints != null)
			builder.languageHints(src.languageHints);
		if (src.instruction != null)
			builder.instruction(src.instruction);
		if (src.phonemeTimestampEnabled != null)
			builder.phonemeTimestampEnabled(src.phonemeTimestampEnabled);
		if (src.wordTimestampEnabled != null)
			builder.wordTimestampEnabled(src.wordTimestampEnabled);
		if (src.enableAigcTag != null)
			builder.enableAigcTag(src.enableAigcTag);
		if (src.aigcPropagator != null)
			builder.aigcPropagator(src.aigcPropagator);
		if (src.aigcPropagateId != null)
			builder.aigcPropagateId(src.aigcPropagateId);
	}

	private static void copyNonNullTo(DashScopeAudioSpeechOptions src, Builder builder) {
		copyTo(src, builder);
	}

	public static class Builder {

		private final DashScopeAudioSpeechOptions options = new DashScopeAudioSpeechOptions();

		public Builder model(@Nullable String model) {
			options.model = model;
			return this;
		}

		public Builder voice(@Nullable String voice) {
			options.voice = voice;
			return this;
		}

		public Builder format(@Nullable String format) {
			options.format = format;
			return this;
		}

		public Builder speed(@Nullable Double speed) {
			options.speed = speed;
			return this;
		}

		public Builder sampleRate(@Nullable Integer sampleRate) {
			options.sampleRate = sampleRate;
			return this;
		}

		public Builder rate(@Nullable Float rate) {
			options.rate = rate;
			return this;
		}

		public Builder pitch(@Nullable Float pitch) {
			options.pitch = pitch;
			return this;
		}

		public Builder volume(@Nullable Integer volume) {
			options.volume = volume;
			return this;
		}

		public Builder textType(@Nullable String textType) {
			options.textType = textType;
			return this;
		}

		public Builder enableSsml(@Nullable Boolean enableSsml) {
			options.enableSsml = enableSsml;
			return this;
		}

		public Builder bitRate(@Nullable Integer bitRate) {
			options.bitRate = bitRate;
			return this;
		}

		public Builder seed(@Nullable Integer seed) {
			options.seed = seed;
			return this;
		}

		public Builder languageHints(@Nullable List<String> languageHints) {
			options.languageHints = languageHints;
			return this;
		}

		public Builder instruction(@Nullable String instruction) {
			options.instruction = instruction;
			return this;
		}

		public Builder phonemeTimestampEnabled(@Nullable Boolean phonemeTimestampEnabled) {
			options.phonemeTimestampEnabled = phonemeTimestampEnabled;
			return this;
		}

		public Builder wordTimestampEnabled(@Nullable Boolean wordTimestampEnabled) {
			options.wordTimestampEnabled = wordTimestampEnabled;
			return this;
		}

		public Builder enableAigcTag(@Nullable Boolean enableAigcTag) {
			options.enableAigcTag = enableAigcTag;
			return this;
		}

		public Builder aigcPropagator(@Nullable String aigcPropagator) {
			options.aigcPropagator = aigcPropagator;
			return this;
		}

		public Builder aigcPropagateId(@Nullable String aigcPropagateId) {
			options.aigcPropagateId = aigcPropagateId;
			return this;
		}

		public DashScopeAudioSpeechOptions build() {
			return options;
		}

	}

}