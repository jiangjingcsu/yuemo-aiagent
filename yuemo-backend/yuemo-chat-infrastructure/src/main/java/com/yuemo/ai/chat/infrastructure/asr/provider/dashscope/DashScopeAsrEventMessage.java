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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.JsonNode;

/**
 * DashScope 语音识别 WebSocket 事件消息（服务端推送的 JSON 结构）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DashScopeAsrEventMessage(@JsonProperty("header") EventMessageHeader header,
		@JsonProperty("payload") EventMessagePayload payload) {

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record EventMessageHeader(@JsonProperty("task_id") String taskId,
			@JsonProperty("event") DashScopeAsrWebSocketClient.EventType event, @JsonProperty("error_code") String code,
			@JsonProperty("error_message") String message) {
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record EventMessagePayload(@JsonProperty("output") JsonNode output, @JsonProperty("usage") JsonNode usage) {
	}

}