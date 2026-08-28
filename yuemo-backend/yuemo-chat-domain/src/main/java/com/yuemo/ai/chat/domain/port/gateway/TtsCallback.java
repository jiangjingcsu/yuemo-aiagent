package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentMeta;
import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * TTS 合成结果回调端口 —— 由 {@code TtsRequester} 在合成过程中异步回调。
 * <p>
 * application 层提供实现（{@code HandlerTtsCallback}，{@code MessageStreamHandler} 内部类）：
 * </p>
 * <ul>
 * <li>{@link #onAudioDelta} → 产出 live {@code AudioDelta} 事件经 EventBus 推送</li>
 * <li>{@link #onAudioEnd} → 直接构造 durable {@code AudioEnded}（应用层技术副作用，不依赖 Session/Turn）</li>
 * <li>{@link #onAudioFailed} → 直接构造 durable {@code AudioFailed}（同上）</li>
 * </ul>
 * <p>
 * <b>事件闭合</b>：每个 {@code AudioStarted} 必须有 {@code AudioEnded} 或 {@code AudioFailed} 闭合，
 * 但 Audio 闭合不受 Step 闭合约束 —— step 终结不等待未完成 TTS，AudioEnded/AudioFailed 可能晚于 StepEnded 产出。
 * </p>
 * <p>
 * <b>线程安全</b>：多个 segment 的回调可能并发触发，实现方调 EventBus.publish 时由
 * per-session ReentrantLock 串行化保证事件顺序。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Requester as TtsRequester
 *     participant Callback as TtsCallback
 *     participant Handler as MessageStreamHandler
 *     participant Session as Session 聚合根
 *
 *     Requester->>Callback: onAudioDelta(segmentId, chunk)
 *     Callback->>Handler: publish(AudioDelta, live)
 *     Requester->>Callback: onAudioEnd(segmentId, meta)
 *     Callback->>Handler: publish(AudioEnded, durable)
 *     Requester->>Callback: onAudioFailed(segmentId, error)
 *     Callback->>Handler: publish(AudioFailed, durable)
 * ```
 * @formatter:on
 */
public interface TtsCallback {

	/**
	 * 音频流增量回调。
	 * <p>
	 * TTS 合成过程中可能多次调用，每次携带一个音频 chunk。实现方产出 live {@code AudioDelta} 事件。
	 * </p>
	 * @param segmentId 分段 ID（与 {@link TtsSegmentRequest#segmentId} 一致）
	 * @param audioChunk 音频字节块（非 null，可能为空数组表示流结束信号）
	 */
	void onAudioDelta(SegmentId segmentId, byte[] audioChunk);

	/**
	 * 音频合成完成回调。
	 * <p>
	 * 实现方调 {@code Session.completeAudio} 由领域产出 durable {@code AudioEnded} 事件， 携带
	 * {@link TtsSegmentMeta}（含 audioRef 与 durationMs）。
	 * </p>
	 * @param segmentId 分段 ID
	 * @param meta 分段合成结果元信息（含 audioRef / durationMs）
	 */
	void onAudioEnd(SegmentId segmentId, TtsSegmentMeta meta);

	/**
	 * 音频合成失败回调。
	 * <p>
	 * 实现方调 {@code Session.failAudio} 由领域产出 durable {@code AudioFailed} 事件。 TTS
	 * 失败是降级场景，不阻断 LLM 文本流，文本已通过 {@code TextEnded} 持久化。
	 * </p>
	 * @param segmentId 分段 ID
	 * @param error 错误信息
	 */
	void onAudioFailed(SegmentId segmentId, ErrorInfo error);

}
