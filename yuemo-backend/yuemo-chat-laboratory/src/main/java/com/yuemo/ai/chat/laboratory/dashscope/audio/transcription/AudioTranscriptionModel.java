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
package com.yuemo.ai.chat.laboratory.dashscope.audio.transcription;

import org.springframework.ai.audio.transcription.AudioTranscriptionPrompt;
import org.springframework.ai.audio.transcription.AudioTranscriptionResponse;
import org.springframework.ai.audio.transcription.TranscriptionModel;
import org.springframework.ai.model.StreamingModel;

/**
 * 音频转录模型接口，支持同步 {@link #call} 和流式 {@link #stream} 两种模式。
 * <p>
 * 继承 Spring AI 的 {@link TranscriptionModel} 和 {@link StreamingModel}， 提供统一的音频转文本能力。
 *
 * @author spring-ai-alibaba
 */
public interface AudioTranscriptionModel
		extends TranscriptionModel, StreamingModel<AudioTranscriptionPrompt, AudioTranscriptionResponse> {

}