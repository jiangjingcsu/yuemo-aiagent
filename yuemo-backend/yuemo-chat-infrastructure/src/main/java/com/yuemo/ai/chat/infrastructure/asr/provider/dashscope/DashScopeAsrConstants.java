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

import java.time.Duration;

/**
 * DashScope ASR（语音识别）精简实现常量。
 * <p>
 * 从实验包 {@code model/dashscope} 抽取 ASR 所需最小闭包时收敛的常量，仅保留 WebSocket 识别链路用到的项， 去掉 TTS/翻译等无关项。
 * </p>
 */
public final class DashScopeAsrConstants {

	private DashScopeAsrConstants() {
	}

	/** DashScope WebSocket 默认端点（华北2-北京） */
	public static final String DEFAULT_WEBSOCKET_URL = "wss://dashscope.aliyuncs.com/api-ws/v1/inference";

	/* ---------- 请求头 ---------- */
	public static final String HEADER_OPENAPI_SOURCE = "X-DashScope-OpenAPISource";

	public static final String HEADER_WORK_SPACE_ID = "X-DashScope-WorkSpace";

	public static final String HEADER_X_ACCEL_BUFFERING = "X-Accel-Buffering";

	public static final String SOURCE_FLAG = "CloudSDK";

	/* ---------- WebSocket 连接超时/线程池参数 ---------- */
	public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(120);

	public static final Duration WRITE_TIMEOUT = Duration.ofSeconds(60);

	public static final Duration READ_TIMEOUT = Duration.ofSeconds(300);

	public static final Duration CONNECTION_IDLE_TIMEOUT = Duration.ofSeconds(300);

	public static final Duration READY_TIMEOUT = Duration.ofSeconds(1);

	public static final int CONNECTION_POOL_SIZE = 32;

	public static final int MAXIMUM_ASYNC_REQUESTS = 32;

	public static final int MAXIMUM_ASYNC_REQUESTS_PER_HOST = 32;

	public static final String HTTP_LOGGING_LEVEL = "NONE";

}