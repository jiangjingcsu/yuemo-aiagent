package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：TTS 分段音频流增量（流式投影，transient 不持久化）。
 * <p>
 * type: session.next.audio.delta, durable: false, stream: AUDIO
 * </p>
 * <p>
 * 由 {@code TtsCallback.onAudioDelta} 回调产出，承载 TTS 合成的音频块字节数据。 前端按 {@code segmentId}
 * 聚合同一分段的 chunk 后拼接播放。
 * </p>
 * <p>
 * 与旧设计的差异：原使用 base64 字符串承载音频数据（{@code audioBase64}）； 新设计改为原始字节数组 {@code audioChunk}，避免
 * base64 编解码开销，序列化层按需选择传输编码（如 SSE 层转 base64）。
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识
 * @param stepId 所属 step 的标识
 * @param audioId 音频流 ID（per-step 独立生成，前端播放聚合键，与 stepId 解耦）
 * @param segmentId 关联的 TTS 分段 ID（与 {@link AudioStarted#segmentId()} 对应）
 * @param audioChunk 音频字节数组（PCM/MP3 等格式，由 TtsRequester 实现决定）
 */
@SessionEventType(value = SessionEventTypes.AUDIO_DELTA, durable = false, stream = EventStream.AUDIO)
public record AudioDelta(SessionId sessionId, TurnId turnId, StepId stepId, AudioId audioId, SegmentId segmentId,
		byte[] audioChunk, Instant timestamp) implements SessionEvent {

	public AudioDelta {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(audioId, "audioId");
		EventValidations.requireNonNull(segmentId, "segmentId");
		// audioChunk 允许空数组（极少数情况下 TTS 可能发空 chunk），但不允许 null
		EventValidations.requireNonNull(audioChunk, "audioChunk");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}