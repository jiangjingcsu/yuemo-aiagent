package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;

/**
 * TTS 分段合成结果元信息值对象。
 * <p>
 * 由 {@code TtsRequester} 实现在合成完成后通过 {@code TtsCallback.onAudioEnd} 回调传入，
 * 承载音频文件引用与时长，最终由领域层 {@code Step.completeAudio} 持久化为 {@code AudioEnded} 事件。
 * </p>
 * <p>
 * {@code audioRef} 为相对路径（相对 workspace audio 目录）或外部 URL，由 TtsRequester 实现统一生成；
 * 投影重建时直接引用此字段，不重放 TTS 副作用。
 * </p>
 *
 * @param segmentId 分段 ID（与 {@link TtsSegmentRequest#segmentId} 一致）
 * @param text 本分段合成的文本（与 {@link TtsSegmentRequest#text} 一致）
 * @param audioRef 音频文件引用（相对路径/URL，非 blank）
 * @param durationMs 音频时长（毫秒，≥ 0）
 */
public record TtsSegmentMeta(SegmentId segmentId, String text, String audioRef, long durationMs) {

	public TtsSegmentMeta {
		Objects.requireNonNull(segmentId, "segmentId 不能为空");
		Objects.requireNonNull(text, "待合成文本不能为空");
		if (text.isBlank()) {
			throw new IllegalArgumentException("待合成文本不能为空白");
		}
		Objects.requireNonNull(audioRef, "audioRef 不能为空");
		if (audioRef.isBlank()) {
			throw new IllegalArgumentException("audioRef 不能为空白");
		}
		if (durationMs < 0) {
			throw new IllegalArgumentException("durationMs 不能为负数: " + durationMs);
		}
	}

}
