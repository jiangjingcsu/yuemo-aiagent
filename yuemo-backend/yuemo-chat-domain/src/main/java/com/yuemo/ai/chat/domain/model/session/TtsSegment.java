package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

/**
 * TTS 待合成文本分段值对象。
 * <p>
 * 由 {@code TtsTriggerPolicy} 在判断达到触发条件时产出，承载本次 TTS 合成需要的文本片段 与合成完成后应更新到的 consumedOffset
 * 游标位置。
 * </p>
 * <p>
 * {@code newConsumedOffset} 始终 ≥ 传入的 {@code consumedOffset}，由策略实现保证； 本值对象仅校验自身字段的合法性。
 * </p>
 *
 * @param text 待合成文本（非 blank）
 * @param newConsumedOffset 合成后更新 consumedOffset 到此位置（≥ 0）
 */
public record TtsSegment(String text, int newConsumedOffset) {

	public TtsSegment {
		Objects.requireNonNull(text, "待合成文本不能为空");
		if (text.isBlank()) {
			throw new IllegalArgumentException("待合成文本不能为空白");
		}
		if (newConsumedOffset < 0) {
			throw new IllegalArgumentException("newConsumedOffset 不能为负数: " + newConsumedOffset);
		}
	}

}
