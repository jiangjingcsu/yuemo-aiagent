package com.yuemo.ai.chat.interfaces.websocket.asr;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.asr.AsrEventListener;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamGateway;
import com.yuemo.ai.chat.domain.port.asr.AsrStreamSession;

import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 双向流式 ASR WebSocket 处理器 —— 前端语音输入的"边说边上屏"入口。
 * <p>
 * 前端在张嘴（VAD onSpeechStart）时发 {@code start} 开启一轮 utterance 会话，说话中被推音频分片，闭嘴
 * （onSpeechEnd）时发 {@code end} 触发最终结果，后端 {@link AsrStreamGateway} 转发到火山 v3，再把
 * partial/final/error 实时回推前端。
 * </p>
 *
 * <p>
 * <b>前端 → 后端</b>（文本控制 + 二进制音频）：
 * <ul>
 * <li>文本 {@code {"type":"start"}}：开启一轮新的 utterance（先关闭上一轮会话）</li>
 * <li>文本 {@code {"type":"end"}}：闭嘴，当前会话发负包触发最终结果</li>
 * <li>二进制：PCM s16le 音频分片（约 200ms/包），无会话时自动开启</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>后端 → 前端</b>（文本）：
 * <ul>
 * <li>文本 {@code {"type":"partial","text":"..."}}：增量识别结果（全量替换语义，前端直接替换上屏）</li>
 * <li>文本 {@code {"type":"final","text":"..."}}：最终确定文本（前端自动提交后清空气泡）</li>
 * <li>文本 {@code {"type":"error","message":"...","code":"..."}}：识别失败</li>
 * </ul>
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant F as 前端(VAD)
 *     participant W as 本WS处理器
 *     participant G as VolcengineAsrStreamGateway
 *     participant V as 火山 v3(WSS)
 *
 *     F->>W: 连接 + {"type":"start"}
 *     W->>G: open(provider, model, listener)
 *     G->>V: establish + full client request
 *     loop 说话中
 *         F-->>W: 二进制音频分片
 *         W->>G: session.sendAudio(chunk)
 *         G->>V: audio only request
 *         V-->>G: partial
 *         G-->>W: listener.onPartial
 *         W-->>F: {"type":"partial","text":...}
 *     end
 *     F->>W: {"type":"end"}
 *     W->>G: session.sendAudioEnd()
 *     G->>V: 负包
 *     V-->>G: final
 *     G-->>W: listener.onFinal
 *     W-->>F: {"type":"final","text":...}
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class AsrStreamWebSocketHandler implements WebSocketHandler {

	private static final String TYPE_START = "start";

	private static final String TYPE_END = "end";

	private static final String TYPE_PARTIAL = "partial";

	private static final String TYPE_FINAL = "final";

	private static final String TYPE_ERROR = "error";

	private final AsrStreamGateway gateway;

	private final JsonMapper objectMapper;

	public AsrStreamWebSocketHandler(AsrStreamGateway gateway) {
		this.gateway = gateway;
		this.objectMapper = JsonMapper.builder().build();
	}

	@Override
	public Mono<Void> handle(WebSocketSession session) {
		Map<String, String> query = parseQuery(session);
		String provider = query.get("provider");
		String model = query.get("model");

		// 当前 utterance 的火山会话（每次 {"type":"start"} 重建）
		AtomicReference<AsrStreamSession> current = new AtomicReference<>();

		// 出站 sink：partial/final/error 经此实时推给前端（unicast 单订阅，由 session.send 订阅）
		Sinks.Many<WebSocketMessage> sink = Sinks.many().unicast().onBackpressureBuffer();

		AsrEventListener listener = new AsrEventListener() {
			@Override
			public void onPartial(String partialText) {
				emit(sink, session, Map.of("type", TYPE_PARTIAL, "text", partialText));
			}

			@Override
			public void onFinal(String finalText) {
				emit(sink, session, Map.of("type", TYPE_FINAL, "text", finalText));
			}

			@Override
			public void onError(ErrorInfo error) {
				emit(sink, session, Map.of("type", TYPE_ERROR, "message", error.message(), "code", error.code()));
			}
		};

		return session.send(sink.asFlux())
			.and(session.receive()
				.doOnNext(message -> handleIncoming(session, message, provider, model, current, listener, sink))
				.then())
			.doFinally(sig -> closeCurrent(current));
	}

	/** 处理一条入站消息：start/end 控制 + 二进制音频分片。 */
	private void handleIncoming(WebSocketSession session, WebSocketMessage message, String provider, String model,
			AtomicReference<AsrStreamSession> current, AsrEventListener listener, Sinks.Many<WebSocketMessage> sink) {
		try {
			if (message.getType() == WebSocketMessage.Type.BINARY) {
				AsrStreamSession active = current.get();
				if (active == null) {
					active = gateway.open(provider, model, listener);
					current.set(active);
				}
				active.sendAudio(toByteArray(message.getPayload().asByteBuffer()));
				return;
			}

			String type = parseControlType(message.getPayloadAsText());
			if (TYPE_START.equals(type)) {
				closeCurrent(current);
				current.set(gateway.open(provider, model, listener));
			}
			else if (TYPE_END.equals(type)) {
				AsrStreamSession active = current.get();
				if (active != null) {
					active.sendAudioEnd();
				}
			}
		}
		catch (Exception e) {
			log.warn("[ASR-WS] 处理入站消息失败: {}", e.getMessage());
			emit(sink, session, Map.of("type", TYPE_ERROR, "message", e.getMessage(), "code", "asr_stream_failed"));
		}
	}

	/** 解析控制消息 type；非 JSON 或解析失败返回 null（按二进制音频处理）。 */
	private String parseControlType(String payload) {
		try {
			JsonNode node = objectMapper.readTree(payload);
			String type = node.path("type").asText(null);
			return type == null || type.isBlank() ? null : type;
		}
		catch (Exception e) {
			return null;
		}
	}

	/** 构造文本消息并推入 sink（幂等 emit，失败仅告警）。 */
	private void emit(Sinks.Many<WebSocketMessage> sink, WebSocketSession session, Map<String, Object> body) {
		try {
			String json = objectMapper.writeValueAsString(body);
			Sinks.EmitResult result = sink.tryEmitNext(session.textMessage(json));
			if (result.isFailure()) {
				log.warn("[ASR-WS] 推送消息失败: {}", result);
			}
		}
		catch (Exception e) {
			log.warn("[ASR-WS] 序列化消息失败: {}", e.getMessage());
		}
	}

	/** 关闭当前 utterance 会话（幂等）。 */
	private static void closeCurrent(AtomicReference<AsrStreamSession> current) {
		AsrStreamSession active = current.getAndSet(null);
		if (active != null) {
			active.close();
		}
	}

	/** ByteBuffer → byte[]（不改变原 buffer 位置）。 */
	private static byte[] toByteArray(ByteBuffer buffer) {
		ByteBuffer copy = buffer.duplicate();
		byte[] bytes = new byte[copy.remaining()];
		copy.get(bytes);
		return bytes;
	}

	/** 解析 query 参数（provider/model）。 */
	private static Map<String, String> parseQuery(WebSocketSession session) {
		String query = session.getHandshakeInfo().getUri().getQuery();
		if (query == null || query.isBlank()) {
			return Map.of();
		}
		Map<String, String> result = new HashMap<>();
		for (String pair : query.split("&")) {
			String[] kv = pair.split("=", 2);
			if (kv.length == 2) {
				result.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
			}
		}
		return result;
	}

}