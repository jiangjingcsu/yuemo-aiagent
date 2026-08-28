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

import org.springframework.ai.audio.tts.TextToSpeechOptions;
import org.springframework.ai.audio.tts.TextToSpeechResponse;
import reactor.core.publisher.Flux;

/**
 * 支持流式文本输入的 TTS 模型接口。
 * <p>
 * 与 {@link org.springframework.ai.audio.tts.TextToSpeechModel} 不同，该接口允许文本增量发送 （例如随 LLM
 * 流式输出逐步可用），为 CosyVoice 和 Qwen TTS Realtime 等模型提供更低延迟。
 *
 * @author spring-ai-alibaba
 */
public interface StreamingInputTextToSpeechModel {

	/**
	 * 使用流式文本输入进行语音合成。
	 * @param textStream 待合成的文本流（例如来自 LLM 流式输出）
	 * @param options TTS 选项，包括模型、音色等
	 * @return 音频响应流（每个元素通常包含一段音频数据块）
	 */
	Flux<TextToSpeechResponse> stream(Flux<String> textStream, TextToSpeechOptions options);

}