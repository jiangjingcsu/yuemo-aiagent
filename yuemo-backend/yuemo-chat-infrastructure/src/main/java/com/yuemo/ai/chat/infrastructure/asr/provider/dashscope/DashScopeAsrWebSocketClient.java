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
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.logging.HttpLoggingInterceptor;
import okio.ByteString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.util.JacksonUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * DashScope 语音识别 WebSocket 客户端（精简版）。
 * <p>
 * 从实验包 {@code DashScopeWebSocketClient} 裁剪而来，仅保留 ASR 识别用到的 binary 模式：
 * </p>
 * <ul>
 * <li>一次性：run-task → task-started → binary data → finish-task → result-generated →
 * task-finished</li>
 * <li>流式： run-task → task-started → N * sendBinary(chunk) → finish-task →
 * result-generated → task-finished</li>
 * </ul>
 * <p>
 * 已剔除 TTS 的 CosyVoice/Sambert/continue-task/textStream 等模式。
 * </p>
 */
public class DashScopeAsrWebSocketClient extends WebSocketListener {

	private final Logger logger = LoggerFactory.getLogger(DashScopeAsrWebSocketClient.class);

	private final DashScopeAsrClientOptions options;

	private final AtomicBoolean isOpen;

	private final ObjectMapper objectMapper;

	private WebSocket webSocketClient;

	/** 为当前连接创建的 OkHttpClient（连接建立时创建，连接终结时关闭，防止每次连接泄漏派生线程池）。 */
	private OkHttpClient httpClient;

	FluxSink<String> textEmitter;

	private ByteBuffer binaryData;

	private String finishTaskMessage;

	/** 流式 ASR 输入：run-task 后逐个发送二进制分片。 */
	private Flux<ByteBuffer> binaryStream;

	private volatile boolean taskStarted = false;

	public DashScopeAsrWebSocketClient(DashScopeAsrClientOptions options) {
		this.options = options;
		this.isOpen = new AtomicBoolean(false);
		this.objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.addModules(JacksonUtils.instantiateAvailableModules())
			.build();
	}

	/**
	 * 一次性：run-task → task-started → binary data → finish-task。
	 * @param runTaskMessage run-task JSON
	 * @param binaryData 完整音频分片
	 * @param finishTaskMessage finish-task JSON
	 * @return 识别文本 Flux（result-generated 事件）
	 */
	public Flux<String> command(String runTaskMessage, ByteBuffer binaryData, String finishTaskMessage) {
		this.binaryData = binaryData;
		this.finishTaskMessage = finishTaskMessage;
		this.binaryStream = null;
		this.taskStarted = false;

		return Flux.<String>create(emitter -> {
			this.textEmitter = emitter;
			logger.info("ASR binary input: Sending run-task message");
			sendText(runTaskMessage);
		}, FluxSink.OverflowStrategy.BUFFER);
	}

	/**
	 * 流式：run-task → task-started → N * sendBinary(chunk) → finish-task。
	 * @param runTaskMessage run-task JSON
	 * @param finishTaskMessage finish-task JSON
	 * @param binaryStream 音频分片流（如麦克风 PCM）
	 * @return 识别文本 Flux（result-generated 事件）
	 */
	public Flux<String> commandStreaming(String runTaskMessage, String finishTaskMessage,
			Flux<ByteBuffer> binaryStream) {
		this.binaryData = null;
		this.finishTaskMessage = finishTaskMessage;
		this.binaryStream = binaryStream;
		this.taskStarted = false;

		return Flux.<String>create(emitter -> {
			this.textEmitter = emitter;
			logger.info("ASR streaming binary: Sending run-task message");
			sendText(runTaskMessage);
		}, FluxSink.OverflowStrategy.BUFFER);
	}

	public void sendText(String text) {
		if (!isOpen.get()) {
			establishWebSocketClient();
			try {
				TimeUnit.SECONDS.sleep(DashScopeAsrConstants.READY_TIMEOUT.getSeconds());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt(); // 恢复中断状态
				throw new RuntimeException("Interrupted while waiting for WebSocket connection", e);
			}
		}
		logger.info("send text: {}", text);
		if (!webSocketClient.send(text)) {
			logger.error("send text failed");
		}
	}

	public void sendBinary(ByteBuffer binary) {
		if (!isOpen.get()) {
			establishWebSocketClient();
		}
		if (binary == null) {
			logger.error("binary data is null");
			return;
		}
		if (!webSocketClient.send(ByteString.of(binary))) {
			logger.error("send binary failed");
		}
	}

	private void establishWebSocketClient() {
		HttpLoggingInterceptor logging = new HttpLoggingInterceptor();
		logging.setLevel(HttpLoggingInterceptor.Level.valueOf(DashScopeAsrConstants.HTTP_LOGGING_LEVEL));
		Dispatcher dispatcher = new Dispatcher();
		dispatcher.setMaxRequests(DashScopeAsrConstants.MAXIMUM_ASYNC_REQUESTS);
		dispatcher.setMaxRequestsPerHost(DashScopeAsrConstants.MAXIMUM_ASYNC_REQUESTS_PER_HOST);

		OkHttpClient.Builder clientBuilder = new OkHttpClient.Builder();
		clientBuilder.connectTimeout(DashScopeAsrConstants.CONNECT_TIMEOUT)
			.readTimeout(DashScopeAsrConstants.READ_TIMEOUT)
			.writeTimeout(DashScopeAsrConstants.WRITE_TIMEOUT)
			.addInterceptor(logging)
			.dispatcher(dispatcher)
			.protocols(Collections.singletonList(Protocol.HTTP_1_1))
			.connectionPool(new ConnectionPool(DashScopeAsrConstants.CONNECTION_POOL_SIZE,
					DashScopeAsrConstants.CONNECTION_IDLE_TIMEOUT.getSeconds(), TimeUnit.SECONDS));
		this.httpClient = clientBuilder.build();

		try {
			this.webSocketClient = httpClient.newWebSocket(buildConnectionRequest(), this);
		}
		catch (Throwable ex) {
			logger.error("create websocket failed: msg={}", ex.getMessage());
			closeHttpClient();
		}
	}

	private Request buildConnectionRequest() {
		Request.Builder bd = new Request.Builder();
		bd.headers(Headers.of(buildHeaders()));
		return bd.url(options.getUrl()).build();
	}

	/** 构建 DashScope WebSocket 请求头（内联自实验包 ApiUtils）。 */
	private Map<String, String> buildHeaders() {
		Map<String, String> headers = new HashMap<>();
		if (options.getApiKey() != null) {
			headers.put("Authorization", "Bearer " + options.getApiKey());
		}
		headers.put("Content-Type", "application/json");
		headers.put("Accept", "application/json");
		headers.put(DashScopeAsrConstants.HEADER_OPENAPI_SOURCE, DashScopeAsrConstants.SOURCE_FLAG);
		headers.put(DashScopeAsrConstants.HEADER_X_ACCEL_BUFFERING, "no");
		if (options.getWorkSpaceId() != null) {
			headers.put(DashScopeAsrConstants.HEADER_WORK_SPACE_ID, options.getWorkSpaceId());
		}
		return headers;
	}

	private String getRequestBody(Response response) {
		if (response != null && response.body() != null) {
			return response.body().toString();
		}
		return "";
	}

	@Override
	public void onOpen(WebSocket webSocket, Response response) {
		logger.info("receive ws event onOpen");
		isOpen.set(true);
	}

	@Override
	public void onClosed(WebSocket webSocket, int code, String reason) {
		logger.info("receive ws event onClosed: code={}, reason={}", code, reason);
		isOpen.set(false);
		emittersComplete("closed");
		closeHttpClient();
	}

	@Override
	public void onClosing(WebSocket webSocket, int code, String reason) {
		logger.info("receive ws event onClosing: code={}, reason={}", code, reason);
		emittersComplete("closing");
		webSocket.close(code, reason);
	}

	@Override
	public void onFailure(WebSocket webSocket, Throwable t, Response response) {
		String failureMessage = String.format("msg=%s, cause=%s, body=%s", t.getMessage(), t.getCause(),
				getRequestBody(response));
		logger.error("receive ws event onFailure: {}", failureMessage);
		isOpen.set(false);
		emittersError("failure", new Exception(failureMessage, t));
		closeHttpClient();
	}

	/** 关闭当前连接对应的 OkHttpClient，释放其派生的线程池等资源。幂等。 */
	private void closeHttpClient() {
		if (this.httpClient != null) {
			this.httpClient.dispatcher().executorService().shutdown();
			this.httpClient.connectionPool().evictAll();
			this.httpClient = null;
		}
		this.webSocketClient = null;
	}

	@Override
	public void onMessage(WebSocket webSocket, String text) {
		logger.debug("receive ws event onMessage(text): text={}", text);
		try {
			DashScopeAsrEventMessage message = this.objectMapper.readValue(text, DashScopeAsrEventMessage.class);
			switch (message.header().event()) {
				case TASK_STARTED:
					logger.info("task started: text={}", text);
					this.taskStarted = true;
					// ASR 一次性：发送完整二进制后 finish-task
					if (this.binaryData != null) {
						sendBinary(this.binaryData);
						sendText(this.finishTaskMessage);
					}
					// ASR 流式：订阅二进制流，逐块发送后 finish-task
					if (this.binaryStream != null) {
						subscribeBinaryStream();
					}
					break;
				case RESULT_GENERATED:
					logger.debug("result generated: text={}", text);
					if (this.textEmitter != null) {
						textEmitter.next(text);
					}
					break;
				case TASK_FINISHED:
					logger.info("task finished: text={}", text);
					emittersComplete("finished");
					break;
				case TASK_FAILED:
					String errorCode = message.header().code() != null ? message.header().code() : "UNKNOWN";
					String errorMessage = message.header().message() != null ? message.header().message()
							: "No error message provided";
					String errorDetail = String.format("Task failed with error_code='%s', error_message='%s'",
							errorCode, errorMessage);
					logger.error("task failed: error_code={}, error_message={}", errorCode, errorMessage);
					emittersError("task failed", new Exception(errorDetail));
					break;
				default:
					break;
			}
		}
		catch (Exception e) {
			logger.error("parse message failed: msg={}", e.getMessage());
		}
	}

	/**
	 * 订阅流式二进制输入，逐块发送；流完成后发送 finish-task。
	 */
	private void subscribeBinaryStream() {
		this.binaryStream.filter(chunk -> chunk != null && chunk.hasRemaining()).doOnNext(chunk -> {
			logger.debug("ASR streaming: sending binary chunk, size={}", chunk.remaining());
			sendBinary(chunk);
		}).doOnError(err -> {
			logger.error("ASR streaming: binary stream error", err);
			emittersError("binary stream error", err);
		}).doOnComplete(() -> {
			logger.info("ASR streaming: binary stream completed, sending finish-task");
			sendText(this.finishTaskMessage);
		}).subscribe();
	}

	@Override
	public void onMessage(WebSocket webSocket, ByteString bytes) {
		logger.debug("receive ws event onMessage(bytes): size={}", bytes.size());
		if (this.textEmitter != null) {
			this.textEmitter.next(bytes.utf8());
		}
	}

	private void emittersComplete(String event) {
		if (this.textEmitter != null && !this.textEmitter.isCancelled()) {
			logger.info("text emitter handling: complete on {}", event);
			this.textEmitter.complete();
		}
	}

	private void emittersError(String event, Throwable t) {
		if (this.textEmitter != null && !this.textEmitter.isCancelled()) {
			logger.info("text emitter handling: error on {}", event);
			this.textEmitter.error(t);
		}
	}

	// @formatter:off
	public enum EventType {

		// receive
		@JsonProperty("task-started")
		TASK_STARTED("task-started"),

		@JsonProperty("result-generated")
		RESULT_GENERATED("result-generated"),

		@JsonProperty("task-finished")
		TASK_FINISHED("task-finished"),

		@JsonProperty("task-failed")
		TASK_FAILED("task-failed"),

		// send
		@JsonProperty("run-task")
		RUN_TASK("run-task"),

		@JsonProperty("finish-task")
		FINISH_TASK("finish-task");

		private final String value;

		EventType(String value) {
			this.value = value;
		}

		public String getValue() {
			return value;
		}
	}

}