package com.yuemo.ai.chat.infrastructure.asr.provider.volcengine;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 火山引擎「大模型流式语音识别 v3」双向流式 WebSocket 客户端。
 * <p>
 * 实现火山 v3 二进制协议（参考 {@code https://www.volcengine.com/docs/6561/1354869}）：
 * <ul>
 * <li>建连时通过 HTTP Header 鉴权（X-Api-Key / X-Api-Resource-Id / X-Api-Connect-Id，新版控制台
 * 只需 API Key，无需 appid），无需 URL 签名</li>
 * <li>首个消息发 full client request（含音频元数据与识别参数）</li>
 * <li>随后逐包推 audio only request（正包，带自增 seq），每包建议 100~200ms 音频</li>
 * <li>说完了发负包（消息类型 specific flag = 0b0010）通知服务端音频结束</li>
 * <li>服务端对每个包回 full server response，携带识别文本（partial 全量替换语义）</li>
 * <li>最终结果判定：服务端发完所有识别结果后，最后一包响应的 header flags 会置 bit1（0x02），
 * 即 isLastPackage（协议级终态信号，与官方 demo ResponseParser 一致）</li>
 * </ul>
 * </p>
 * <p>
 * 回调契约：{@link VolcengineAsrCallback#onPartial} 可多次触发（全量替换语义，前端直接替换上屏），
 * {@link VolcengineAsrCallback#onFinal} 仅触发一次（收到 isLastPackage 响应时取最后一条非空文本）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant C as VolcengineV3WsClient
 *     participant S as 火山 v3(WSS)
 *
 *     C->>S: HTTP 升级(鉴权 Header)
 *     C->>S: full client request(JSON)
 *     loop 逐包推音频
 *         C->>S: audio only request(seq=n, PCM)
 *         S-->>C: full server response(partial 文本, flags=0x01)
 *     end
 *     C->>S: 负包(最后一包)
 *     loop 服务端继续返回更新的文本
 *         S-->>C: full server response(partial 文本, flags=0x01)
 *     end
 *     S-->>C: full server response(last 包, flags=0x02)
 *     Note over C: isLastPackage → onFinal(lastText)
 * ```
 * @formatter:on
 */
@Slf4j
public class VolcengineV3WsClient extends WebSocketListener {

	// ---- 二进制协议常量（header 各字段的位布局）----
	/** Message type: full client request */
	private static final int MT_FULL_CLIENT_REQUEST = 1;

	/** Message type: full server response */
	private static final int MT_FULL_SERVER_RESPONSE = 9;

	/** Message type: server error */
	private static final int MT_SERVER_ERROR = 15;

	/** Serialization=JSON(1), Compression=no compression(0) → byte2 */
	private static final byte HEADER_BYTE2_JSON = 0x10;

	/** 音频正包：Message type=2(audio), flags=0b0001（携带 sequence）→ byte1 = 0x21 */
	private static final byte AUDIO_POSITIVE_FLAG = 0x21;

	/** 负包（最后一包）：Message type=2(audio), flags=0b0010（无 sequence，仅指示最后一包）→ byte1 = 0x22 */
	private static final byte AUDIO_END_FLAG = 0x22;

	/** 连接超时 */
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** read 超时（长时间无结果时判断连接故障） */
	private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

	/** 建连等待时间（秒） */
	private static final long READY_WAIT_SECONDS = 2;

	/** 转录流失败错误码 */
	private static final String STREAM_FAILED_CODE = "asr_stream_failed";

	private final OkHttpClient httpClient;

	private final String wsUrl;

	private final String apiKey;

	private final String resourceId;

	private final String audioFormat;

	private final int sampleRate;

	private final int bits;

	private final int channel;

	private final VolcengineAsrCallback callback;

	private final ObjectMapper objectMapper;

	// ponytail: full client request 已占用 sequence=1，音频正包从 2 开始（服务端 autoAssignedSequence 从
	// 2 计）
	private final AtomicInteger seq = new AtomicInteger(1);

	private final AtomicBoolean isOpen = new AtomicBoolean(false);

	private final AtomicBoolean finished = new AtomicBoolean(false);

	/** 已发送负包（识别结束标志）：此后不再触发 partial，等 isLastPackage 触发 onFinal */
	private final AtomicBoolean endSent = new AtomicBoolean(false);

	/** 最后一条非空响应文本（isLastPackage 响应到达时取此作为最终结果） */
	private volatile String lastText = "";

	private WebSocket webSocket;

	/**
	 * 构造火山 v3 双向流式客户端。
	 * <p>
	 * wsUrl 为生效端点，由上层 {@code AsrProviderDefinition.effectiveWsUrl()} 解析（volcengine 留空时已按
	 * type 使用默认端点），此处必填；null/空白属于调用方契约违规，快速失败。
	 * </p>
	 * @param wsUrl WebSocket 生效端点（必填，非 null 非空白）
	 * @param apiKey X-Api-Key（Provider 级 API Key，新版控制台获取）
	 * @param resourceId X-Api-Resource-Id（Model 级资源 ID，如 volc.seedasr.sauc.duration）
	 * @param audioFormat 音频容器格式（pcm / wav）
	 * @param sampleRate 采样率（火山 v3 仅支持 16000）
	 * @param bits 采样位数（固定 16）
	 * @param channel 声道数（单声道 1）
	 * @param callback 识别回调
	 */
	public VolcengineV3WsClient(String wsUrl, String apiKey, String resourceId, String audioFormat, int sampleRate,
			int bits, int channel, VolcengineAsrCallback callback) {
		if (wsUrl == null || wsUrl.isBlank()) {
			throw new IllegalArgumentException("wsUrl 不能为空（应由上层 AsrProviderDefinition.effectiveWsUrl() 解析）");
		}
		this.wsUrl = wsUrl;
		this.apiKey = apiKey;
		this.resourceId = resourceId;
		this.audioFormat = audioFormat;
		this.sampleRate = sampleRate;
		this.bits = bits;
		this.channel = channel;
		this.callback = callback;
		this.objectMapper = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
			.build();
		this.httpClient = new OkHttpClient.Builder().connectTimeout(CONNECT_TIMEOUT).readTimeout(READ_TIMEOUT).build();
	}

	/**
	 * 建立连接并发送 full client request。连接成功后自动发送 full client request（含音频元数据与识别参数）。
	 */
	public void connect() {
		Request request = new Request.Builder().url(this.wsUrl)
			.addHeader("X-Api-Key", apiKey)
			.addHeader("X-Api-Resource-Id", resourceId)
			.addHeader("X-Api-Connect-Id", UUID.randomUUID().toString())
			.build();
		this.webSocket = httpClient.newWebSocket(request, this);
		// 等待 onOpen 后才可发 full client request
		long deadline = System.currentTimeMillis() + READY_WAIT_SECONDS * 1000L;
		while (!isOpen.get() && System.currentTimeMillis() < deadline) {
			try {
				TimeUnit.MILLISECONDS.sleep(50);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		if (!isOpen.get()) {
			callback.onError(new ErrorInfo("火山 v3 WebSocket 连接超时", STREAM_FAILED_CODE, null, true));
			return;
		}
		sendFullClientRequest();
	}

	@Override
	public void onOpen(WebSocket webSocket, Response response) {
		log.debug("[火山V3] WS 连接建立, code={}", response != null ? response.code() : "?");
		isOpen.set(true);
	}

	@Override
	public void onMessage(WebSocket webSocket, ByteString bytes) {
		log.debug("[火山V3] 收到服务端消息 | bytes={}", bytes.size());
		parseServerMessage(bytes.toByteArray());
	}

	@Override
	public void onFailure(WebSocket webSocket, Throwable t, Response response) {
		log.warn("[火山V3] WS 连接失败: {}", t.getMessage());
		isOpen.set(false);
		// 用 compareAndSet 保证 onError 与 onFinal（isLastPackage 触发）互斥，只回调一次
		if (finished.compareAndSet(false, true)) {
			callback.onError(new ErrorInfo("火山 v3 连接失败: " + t.getMessage(), STREAM_FAILED_CODE, null, true));
		}
	}

	@Override
	public void onClosed(WebSocket webSocket, int code, String reason) {
		log.debug("[火山V3] WS 关闭: code={}, reason={}", code, reason);
		isOpen.set(false);
		// 连接关闭兜底：正常情况 onFinal 已由 isLastPackage 触发；此处防止服务端未发 last 包就关闭连接
		// 的极端场景（仅在尚未 finished 且已有 lastText 时触发）
		if (finished.compareAndSet(false, true) && !lastText.isEmpty()) {
			callback.onFinal(lastText);
		}
	}

	/**
	 * 推送一帧音频（audio only request 正包）。每次调用前必须先 {@link #connect()}。
	 * @param audio 音频字节（PCM s16le，单声道 16k）
	 */
	public void sendAudio(byte[] audio) {
		if (!isOpen.get()) {
			log.warn("[火山V3] 连接未就绪，丢弃音频包");
			return;
		}
		byte[] frame = buildAudioPositiveFrame(audio);
		webSocket.send(ByteString.of(frame));
	}

	/**
	 * 发送负包（最后一包），通知服务端音频结束。之后不再发送音频，等服务端回 isLastPackage 响应触发 onFinal。
	 */
	public void sendAudioEnd() {
		if (!isOpen.get()) {
			return;
		}
		endSent.set(true);
		webSocket.send(ByteString.of(buildAudioEndFrame()));
	}

	/** 关闭连接并释放资源（幂等）。 */
	public void close() {
		if (webSocket != null) {
			webSocket.close(1000, "client close");
		}
		httpClient.dispatcher().executorService().shutdown();
	}

	// ---- full client request 构造 ----

	private void sendFullClientRequest() {
		byte[] json = toJsonBytes(buildFullClientRequestJson());
		ByteBuffer buffer = ByteBuffer.allocate(4 + 4 + json.length).order(ByteOrder.BIG_ENDIAN);
		buffer.put(new byte[] { (byte) 0x11, (byte) (MT_FULL_CLIENT_REQUEST << 4), HEADER_BYTE2_JSON, 0x00 });
		buffer.putInt(json.length);
		buffer.put(json);
		webSocket.send(ByteString.of(buffer.array()));
	}

	private Map<String, Object> buildFullClientRequestJson() {
		return Map.of("user", Map.of("uid", "yuemo"), "audio",
				Map.of("format", audioFormat, "codec", "raw", "rate", sampleRate, "bits", bits, "channel", channel),
				"request", Map.of("model_name", "bigmodel", "enable_itn", true, "enable_punc", true, "enable_ddc",
						false, "result_type", "full"));
	}

	// ---- audio only request 构造 ----

	private byte[] buildAudioPositiveFrame(byte[] audio) {
		int sn = seq.incrementAndGet();
		ByteBuffer buffer = ByteBuffer.allocate(4 + 4 + 4 + audio.length).order(ByteOrder.BIG_ENDIAN);
		buffer.put((byte) 0x11);
		buffer.put(AUDIO_POSITIVE_FLAG); // audio + seq 正
		buffer.put(HEADER_BYTE2_JSON);
		buffer.put((byte) 0x00);
		buffer.putInt(sn); // sequence
		buffer.putInt(audio.length); // payload size
		buffer.put(audio);
		return buffer.array();
	}

	private byte[] buildAudioEndFrame() {
		// 负包：无 sequence，仅指示最后一包，payload 为空
		ByteBuffer buffer = ByteBuffer.allocate(4 + 4).order(ByteOrder.BIG_ENDIAN);
		buffer.put((byte) 0x11);
		buffer.put(AUDIO_END_FLAG);
		buffer.put(HEADER_BYTE2_JSON);
		buffer.put((byte) 0x00);
		buffer.putInt(0); // payload size = 0
		return buffer.array();
	}

	// ---- server response 解析 ----

	/**
	 * 解析服务端响应。
	 * <p>
	 * 火山 v3 协议 header byte1 低 4 位为 message type specific flags（参考官方文档
	 * <a href="https://www.volcengine.com/docs/6561/1354869">协议字段说明</a>）：
	 * <ul>
	 * <li>bit0 (0x01)：携带 sequence（正包响应带，last 包响应不带）</li>
	 * <li>bit1 (0x02)：最后一包标志（服务端发完所有识别结果后，最后一包响应会置此位）</li>
	 * </ul>
	 * 官方 demo ResponseParser
	 * 同款解析：{@code if flags & 0x02: response.is_last_package = True}。
	 * </p>
	 */
	private void parseServerMessage(byte[] data) {
		if (data.length < 4) {
			return;
		}
		int msgType = (data[1] >> 4) & 0x0F;
		int flags = data[1] & 0x0F;
		if (msgType != MT_FULL_SERVER_RESPONSE && msgType != MT_SERVER_ERROR) {
			log.debug("[火山V3] 忽略未知消息类型: {}", msgType);
			return;
		}
		ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
		buffer.position(4); // 跳过 header
		// flags & 0x01：携带 sequence（partial 响应带 4 字节 sequence，last 包响应不带）
		if ((flags & 0x01) != 0) {
			buffer.getInt(); // 跳过 sequence
		}
		// flags & 0x02：最后一包标志（协议级终态信号，可靠）
		boolean isLastPackage = (flags & 0x02) != 0;
		int payloadSize = buffer.getInt();
		if (payloadSize <= 0 || buffer.remaining() < payloadSize) {
			return;
		}
		byte[] payload = new byte[payloadSize];
		buffer.get(payload);
		if (msgType == MT_SERVER_ERROR) {
			handleServerError(new String(payload, StandardCharsets.UTF_8));
			return;
		}
		handleServerResponse(payload, isLastPackage);
	}

	private void handleServerResponse(byte[] payload, boolean isLastPackage) {
		try {
			JsonNode root = objectMapper.readTree(payload);
			// 正常 full server response 的 payload 直接是识别结果（audio_info + result），无顶层 code 字段。
			// 错误（错误码/消息）只在 SERVER_ERROR_RESPONSE(0b1111) 消息类型里出现，由 handleServerError 处理。
			JsonNode resultNode = root.path("result");
			String text = resultNode.path("text").asText("");
			if (!text.isEmpty()) {
				lastText = text;
			}
			// isLastPackage：协议级终态信号，服务端发完所有识别结果后最后一包置 flags & 0x02。
			// 用 compareAndSet 保证 onFinal 只触发一次（与 onFailure/onClosed 互斥）。
			if (isLastPackage) {
				if (finished.compareAndSet(false, true)) {
					log.debug("[火山V3] 收到 last 包，触发 onFinal | lastTextLen={}", lastText.length());
					callback.onFinal(lastText);
					if (webSocket != null) {
						webSocket.close(1000, "client final close");
					}
				}
				return;
			}
			// partial 实时上屏（全量替换语义）。发负包后不再触发 partial，等服务端回 last 包。
			if (!endSent.get()) {
				callback.onPartial(text);
			}
		}
		catch (Exception e) {
			log.warn("[火山V3] 解析服务端响应失败: {}", e.getMessage(), e);
		}
	}

	private void handleServerError(String payload) {
		log.warn("[火山V3] 服务端错误: {}", payload);
		callback.onError(new ErrorInfo("火山 v3 服务端错误", STREAM_FAILED_CODE, null, true));
	}

	private byte[] toJsonBytes(Map<String, Object> map) {
		try {
			return objectMapper.writeValueAsBytes(map);
		}
		catch (Exception e) {
			throw new IllegalStateException("序列化 full client request 失败", e);
		}
	}

	// ---- 回调契约 ----

	/** 火山 v3 识别回调。 */
	public interface VolcengineAsrCallback {

		/** 增量 partial 回调（全量替换语义，可多次触发）。 */
		void onPartial(String partialText);

		/** 最终结果回调（仅触发一次，之后不再有回调）。 */
		void onFinal(String finalText);

		/** 失败回调（仅触发一次）。 */
		void onError(ErrorInfo error);

	}

}