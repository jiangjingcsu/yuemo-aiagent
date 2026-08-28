package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：TTS 分段音频流开始（音频流 durable）。
 * <p>
 * type: session.next.audio.started, durable: true, stream: AUDIO
 * </p>
 * <p>
 * 由 {@code MessageStreamHandler} 在 TTS 触发策略命中时产出，标志一个 TTS 分段合成的开始，并写入独立音频事件文件
 * （{@code <sessionId>.audio.jsonl}）供回放时提供分段文本归属（修复 AudioFailed 无文本的问题）。 前端据此创建音频播放器准备接收对应
 * {@code segmentId} 的 {@link AudioDelta}。
 * </p>
 * <p>
 * 每段一个 int 型序号 {@link SegmentId}（audioId 内从 0 起连续递增）， 一个 audioId（step）内可有多组分段，
 * 每段独立合成与播放，支持流式分段触发。
 * </p>
 *
 * @param turnId 所属 turn 的唯一标识
 * @param stepId 所属 step 的标识
 * @param audioId 音频流 ID（per-step 独立生成，前端播放聚合键，与 stepId 解耦）
 * @param segmentId TTS 分段序号（int，audioId 内从 0 起，多个分段各有一个）
 * @param text 本段待合成的文本
 * @param format 本段合成产出的音频格式（扩展名无前缀，如 "mp3"/"wav"/"aiff"），前端据此确定 MIME 类型； 兼容旧持久化事件为
 * null（前端回退到字节前缀嗅探）
 */
@SessionEventType(value = SessionEventTypes.AUDIO_STARTED, durable = true, stream = EventStream.AUDIO)
public record AudioStarted(SessionId sessionId, TurnId turnId, StepId stepId, AudioId audioId, SegmentId segmentId,
		String text, String format, Instant timestamp) implements SessionEvent {

	public AudioStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(audioId, "audioId");
		EventValidations.requireNonNull(segmentId, "segmentId");
		// text 允许空字符串（极少数情况下 TTS 触发策略可能产生空段），但不允许 null
		EventValidations.requireNonNull(text, "text");
		// format 允许 null：兼容旧持久化事件（新增字段前无此信息），前端回退嗅探
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}