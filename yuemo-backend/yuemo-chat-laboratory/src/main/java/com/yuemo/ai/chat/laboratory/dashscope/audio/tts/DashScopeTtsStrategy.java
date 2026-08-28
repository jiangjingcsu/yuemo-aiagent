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

import org.springframework.ai.audio.tts.TextToSpeechResponse;
import reactor.core.publisher.Flux;

/**
 * 不同 TTS 后端（Qwen-TTS、Sambert、CosyVoice、Qwen TTS Realtime）的策略接口。
 *
 * @author spring-ai-alibaba
 */
public interface DashScopeTtsStrategy {

	/**
	 * 当前策略是否支持指定的模型。
	 */
	boolean supports(String modelName);

	/**
	 * 同步调用 - 返回完整音频。仅 Qwen-TTS 支持。
	 */
	default TextToSpeechResponse call(String text, DashScopeAudioSpeechOptions options) {
		throw new UnsupportedOperationException("模型 " + options.getModel() + " 不支持同步调用");
	}

	/**
	 * 流式音频输出。所有模型都支持。
	 */
	Flux<TextToSpeechResponse> stream(String text, DashScopeAudioSpeechOptions options);

}