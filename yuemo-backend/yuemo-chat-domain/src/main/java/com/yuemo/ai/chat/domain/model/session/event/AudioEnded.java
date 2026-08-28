package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentMeta;
import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：TTS 分段音频流结束（音频流 durable）。
 * <p>
 * type: session.next.audio.ended, durable: true, stream: AUDIO
 * </p>
 * <p>
 * 由 {@code HandlerTtsCallback.onAudioEnd} 在 TTS 合成完成时直接构造（应用层技术副作用，不改变 Session 聚合根状态），
 * 写入独立音频事件文件。携带分段元信息（含 {@code audioRef} 与 {@code durationMs}），便于回放时引用已持久化的音频文件。
 * </p>
 * <p>
 * 异步语义：TTS 合成是异步副作用，{@code AudioEnded} 可能晚于 {@code StepEnded}/{@code TurnEnded} 产出，
 * 但音频事件与 turn/step/session 生命周期解耦，落盘与播放在 turn 结束后仍正常进行。
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识
 * @param stepId 所属 step 的标识
 * @param audioId 音频流 ID（per-step 独立生成，前端播放聚合键）
 * @param segmentId TTS 分段 ID（与 {@link AudioStarted#segmentId()} 对应）
 * @param meta TTS 分段元信息（含 audioRef/durationMs 等）
 */
@SessionEventType(value = SessionEventTypes.AUDIO_ENDED, durable = true, stream = EventStream.AUDIO)
public record AudioEnded(SessionId sessionId, TurnId turnId, StepId stepId, AudioId audioId, SegmentId segmentId,
		TtsSegmentMeta meta, Instant timestamp) implements SessionEvent {

	public AudioEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(audioId, "audioId");
		EventValidations.requireNonNull(segmentId, "segmentId");
		EventValidations.requireNonNull(meta, "meta");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}