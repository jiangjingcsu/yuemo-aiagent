package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * 事件：TTS 分段音频流失败（音频流 durable）。
 * <p>
 * type: session.next.audio.failed, durable: true, stream: AUDIO
 * </p>
 * <p>
 * 由 {@code HandlerTtsCallback.onAudioFailed} 在 TTS 合成失败时直接构造并写入独立音频事件文件。记录 TTS 失败事实，
 * 便于回放时展示失败态（配合 {@link AudioStarted#text()} 提供分段文本）。
 * </p>
 * <p>
 * 降级语义：TTS 失败是降级场景，不阻断 LLM 文本输出。文本已通过 {@code TextEnded} 持久化， TTS 失败只影响音频播放。
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识
 * @param stepId 所属 step 的标识
 * @param audioId 音频流 ID（per-step 独立生成，前端播放聚合键）
 * @param segmentId TTS 分段 ID（与 {@link AudioStarted#segmentId()} 对应）
 * @param error 错误信息（含错误码、消息、可重试标记）
 */
@SessionEventType(value = SessionEventTypes.AUDIO_FAILED, durable = true, stream = EventStream.AUDIO)
public record AudioFailed(SessionId sessionId, TurnId turnId, StepId stepId, AudioId audioId, SegmentId segmentId,
		ErrorInfo error, Instant timestamp) implements SessionEvent {

	public AudioFailed {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(audioId, "audioId");
		EventValidations.requireNonNull(segmentId, "segmentId");
		EventValidations.requireNonNull(error, "error");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}