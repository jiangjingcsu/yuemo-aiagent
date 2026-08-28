package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * TTS 分段序号值对象 —— int 型，在单个音频流（audioId/step）内从 0 起连续递增。
 * <p>
 * 一个 step 内的 TTS 分段按触发顺序编号 0、1、2...，前端收到分段事件后依据该序号连续性做顺序播放， 避免多分段异步并发合成时「谁先到播谁」导致的乱序。与
 * {@link AudioId} 组合成唯一键： {@code (audioId, segmentId)} 唯一标识一次分段合成。
 * </p>
 * <p>
 * 与 {@link Identifier}（String branded 全局唯一）语义正交，实现 {@link IntIdentifier}。
 * </p>
 *
 * @param value 分段序号（≥ 0，音频流内从 0 起）
 */
public record SegmentId(@JsonValue int value) implements IntIdentifier {

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public SegmentId {
		if (value < 0) {
			throw new IllegalArgumentException("TTS 分段序号不能为负数: " + value);
		}
	}

	/** 从序号构造 TTS 分段 ID（用于反序列化） */
	@JsonCreator
	public static SegmentId of(int value) {
		return new SegmentId(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}