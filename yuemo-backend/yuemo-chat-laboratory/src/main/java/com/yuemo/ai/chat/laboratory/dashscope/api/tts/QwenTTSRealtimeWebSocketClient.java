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
package com.yuemo.ai.chat.laboratory.dashscope.api.tts;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.yuemo.ai.chat.laboratory.dashscope.api.ApiUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.annotation.Nullable;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * Qwen TTS Realtime 协议的 WebSocket 客户端（append/commit 协议）。
 * <p>
 * 服务端事件处理（参考 <a href=
 * "https://help.aliyun.com/zh/model-studio/qwen-tts-realtime-server-events">服务端事件</a>）：
 * <ul>
 * <li>error - 服务端/客户端错误</li>
 * <li>session.created - 会话就绪，可发送 append/commit/finish</li>
 * <li>session.updated - 对 session.update 的响应</li>
 * <li>input_text_buffer.committed - 对 commit 的响应</li>
 * <li>input_text_buffer.cleared - 对 clear 的响应</li>
 * <li>response.created - 为 commit 创建响应</li>
 * <li>response.output_item.added - 新输出项</li>
 * <li>response.content_part.added - 新内容部分</li>
 * <li>response.audio.delta - 音频块（"delta" 字段中的 base64）</li>
 * <li>response.content_part.done - 内容部分完成</li>
 * <li>response.output_item.done - 输出项完成</li>
 * <li>response.audio.done - 音频生成完成</li>
 * <li>response.done - 响应合成完成</li>
 * <li>session.finished - 会话结束，服务端将关闭连接</li>
 * </ul>
 * 音频通过 JSON 的 response.audio.delta 事件传递，而非二进制帧。
 *
 * @author spring-ai-alibaba
 */
public class QwenTTSRealtimeWebSocketClient extends WebSocketListener {

	private static final Logger log = LoggerFactory.getLogger(QwenTTSRealtimeWebSocketClient.class);

	private final String url;

	private final String apiKey;

	@Nullable
	private final String workSpaceId;

	private final Map<String, String> customHeaders;

	private final ObjectMapper objectMapper;

	@Nullable
	private WebSocket webSocket;

	@Nullable
	private volatile FluxSink<ByteBuffer> binarySink;

	private volatile boolean sessionCreated = false;

	private final AtomicBoolean completed = new AtomicBoolean(false);

	public QwenTTSRealtimeWebSocketClient(String url, String apiKey, @Nullable String workSpaceId,
			Map<String, String> customHeaders, ObjectMapper objectMapper) {
		this.url = url;
		this.apiKey = apiKey;
		this.workSpaceId = workSpaceId;
		this.customHeaders = customHeaders != null ? customHeaders : Collections.emptyMap();
		this.objectMapper = objectMapper;
	}

	/**
	 * 流式 TTS：连接 -> append -> commit -> finish -> 接收音频 delta（JSON response.audio.delta 中的
	 * base64）。
	 */
	public Flux<ByteBuffer> stream(String text) {
		return Flux.<ByteBuffer>create(sink -> {
			this.binarySink = sink;
			connect();
			waitForSessionCreated();
			appendText(text);
			commit();
			finish();
		});
	}

	/**
	 * 流式 TTS（流式文本输入）：连接 -> 对每个文本 append -> commit -> finish -> 接收音频 delta。
	 */
	public Flux<ByteBuffer> stream(Flux<String> textStream) {
		return Flux.<ByteBuffer>create(sink -> {
			this.binarySink = sink;
			connect();
			waitForSessionCreated();
			textStream.doOnNext(this::appendText).doOnComplete(() -> {
				commit();
				finish();
			}).doOnError(this::safeCompleteError).subscribe();
		});
	}

	private void connect() {
		Map<String, String> headers = ApiUtils.getMapContentHeaders(apiKey, false, workSpaceId, customHeaders);
		Request request = new Request.Builder().url(url).headers(Headers.of(headers)).build();
		OkHttpClient client = new OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS)
			.readTimeout(300, TimeUnit.SECONDS)
			.writeTimeout(60, TimeUnit.SECONDS)
			.build();
		webSocket = client.newWebSocket(request, this);
	}

	private void waitForSessionCreated() {
		int maxWait = 10;
		for (int i = 0; i < maxWait && !sessionCreated; i++) {
			try {
				Thread.sleep(500);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new RuntimeException("等待 session.created 超时", e);
			}
		}
		if (!sessionCreated) {
			throw new RuntimeException("等待 session.created 超时");
		}
	}

	private void appendText(String text) {
		sendMessage(Map.of(QwenTTSRealtimeConstants.PROTOCOL_EVENT_ID, generateEventId(),
				QwenTTSRealtimeConstants.PROTOCOL_TYPE, QwenTTSRealtimeConstants.PROTOCOL_EVENT_TYPE_APPEND_TEXT,
				QwenTTSRealtimeConstants.PROTOCOL_TEXT, text));
	}

	private void commit() {
		sendMessage(Map.of(QwenTTSRealtimeConstants.PROTOCOL_EVENT_ID, generateEventId(),
				QwenTTSRealtimeConstants.PROTOCOL_TYPE, QwenTTSRealtimeConstants.PROTOCOL_EVENT_TYPE_COMMIT));
	}

	private void finish() {
		sendMessage(Map.of(QwenTTSRealtimeConstants.PROTOCOL_EVENT_ID, generateEventId(),
				QwenTTSRealtimeConstants.PROTOCOL_TYPE, QwenTTSRealtimeConstants.PROTOCOL_EVENT_SESSION_FINISH));
	}

	private void sendMessage(Map<String, Object> message) {
		try {
			String json = objectMapper.writeValueAsString(message);
			if (webSocket != null) {
				webSocket.send(json);
			}
		}
		catch (Exception e) {
			throw new RuntimeException("发送消息失败", e);
		}
	}

	private static String generateEventId() {
		return "event_" + UUID.randomUUID().toString().replace("-", "");
	}

	private void safeComplete() {
		if (completed.compareAndSet(false, true) && binarySink != null && !binarySink.isCancelled()) {
			binarySink.complete();
		}
	}

	private void safeCompleteError(Throwable t) {
		if (completed.compareAndSet(false, true) && binarySink != null && !binarySink.isCancelled()) {
			binarySink.error(t);
		}
	}

	private void emitAudioFromDelta(String base64Delta) {
		if (base64Delta == null || base64Delta.isEmpty()) {
			return;
		}
		try {
			byte[] decoded = Base64.getDecoder().decode(base64Delta);
			if (decoded != null && decoded.length > 0 && binarySink != null && !binarySink.isCancelled()) {
				binarySink.next(ByteBuffer.wrap(decoded));
			}
		}
		catch (IllegalArgumentException e) {
			log.warn("base64 音频 delta 解码失败: {}", e.getMessage());
		}
	}

	@Override
	public void onOpen(WebSocket webSocket, Response response) {
		log.debug("WebSocket 已打开");
	}

	@Override
	public void onMessage(WebSocket webSocket, String text) {
		try {
			JsonNode node = objectMapper.readTree(text);
			if (!node.has(QwenTTSRealtimeConstants.PROTOCOL_TYPE)) {
				log.debug("收到无 type 的消息");
				return;
			}

			String type = node.get(QwenTTSRealtimeConstants.PROTOCOL_TYPE).asText();
			switch (type) {
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_ERROR -> handleError(node);
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_SESSION_CREATED -> {
					sessionCreated = true;
					if (log.isDebugEnabled() && node.has(QwenTTSRealtimeConstants.PROTOCOL_SESSION)) {
						JsonNode session = node.get(QwenTTSRealtimeConstants.PROTOCOL_SESSION);
						if (session.has(QwenTTSRealtimeConstants.PROTOCOL_SESSION_ID)) {
							log.debug("会话已创建: {}", session.get(QwenTTSRealtimeConstants.PROTOCOL_SESSION_ID).asText());
						}
					}
				}
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_SESSION_UPDATED -> log.debug("会话已更新");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_INPUT_BUFFER_COMMITTED -> log.debug("输入文本缓冲区已提交");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_INPUT_BUFFER_CLEARED -> log.debug("输入文本缓冲区已清除");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_RESPONSE_CREATED -> log.debug("响应已创建");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_OUTPUT_ITEM_ADDED -> log.debug("响应输出项已添加");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_CONTENT_PART_ADDED -> log.debug("响应内容部分已添加");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_AUDIO_DELTA -> {
					if (node.has(QwenTTSRealtimeConstants.PROTOCOL_DELTA)) {
						String delta = node.get(QwenTTSRealtimeConstants.PROTOCOL_DELTA).asText();
						emitAudioFromDelta(delta);
					}
				}
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_CONTENT_PART_DONE -> log.debug("响应内容部分完成");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_OUTPUT_ITEM_DONE -> log.debug("响应输出项完成");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_AUDIO_DONE -> log.debug("响应音频完成");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_RESPONSE_DONE -> log.debug("响应完成");
				case QwenTTSRealtimeConstants.PROTOCOL_RESPONSE_TYPE_SESSION_FINISHED -> {
					log.debug("会话结束");
					safeComplete();
				}
				default -> log.debug("收到事件: {}", type);
			}
		}
		catch (Exception e) {
			log.warn("消息解析失败: {}", e.getMessage());
			safeCompleteError(e);
		}
	}

	/**
	 * 解析错误事件。结构：{ "type": "error", "error": { "code": "...", "message": "..." } }
	 */
	private void handleError(JsonNode node) {
		String code = "UNKNOWN";
		String message = "No error message";
		if (node.has(QwenTTSRealtimeConstants.PROTOCOL_ERROR)) {
			JsonNode err = node.get(QwenTTSRealtimeConstants.PROTOCOL_ERROR);
			if (err.isObject()) {
				if (err.has(QwenTTSRealtimeConstants.PROTOCOL_ERROR_CODE)) {
					code = err.get(QwenTTSRealtimeConstants.PROTOCOL_ERROR_CODE).asText();
				}
				if (err.has(QwenTTSRealtimeConstants.PROTOCOL_ERROR_MESSAGE)) {
					message = err.get(QwenTTSRealtimeConstants.PROTOCOL_ERROR_MESSAGE).asText();
				}
			}
			else {
				message = err.asText();
			}
		}
		log.error("服务端错误: code={}, message={}", code, message);
		safeCompleteError(new RuntimeException("Qwen TTS Realtime 错误: code=" + code + ", message=" + message));
	}

	@Override
	public void onMessage(WebSocket webSocket, ByteString bytes) {
		// 音频通常通过 JSON response.audio.delta 传递，同时支持二进制帧回退
		if (binarySink != null && !binarySink.isCancelled() && bytes != null && bytes.size() > 0) {
			binarySink.next(bytes.asByteBuffer());
		}
	}

	@Override
	public void onClosing(WebSocket webSocket, int code, String reason) {
		log.debug("WebSocket 关闭中: code={}, reason={}", code, reason);
	}

	@Override
	public void onClosed(WebSocket webSocket, int code, String reason) {
		log.debug("WebSocket 已关闭: code={}, reason={}", code, reason);
		safeComplete();
	}

	@Override
	public void onFailure(WebSocket webSocket, Throwable t, @Nullable Response response) {
		log.error("WebSocket 连接失败: {}", t.getMessage());
		safeCompleteError(t);
	}

	public void close() {
		if (webSocket != null) {
			webSocket.close(1000, "bye");
		}
	}

}