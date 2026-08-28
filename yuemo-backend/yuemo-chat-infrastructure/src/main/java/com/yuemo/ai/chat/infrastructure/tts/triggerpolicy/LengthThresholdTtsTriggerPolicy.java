package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

/**
 * 长度阈值 TTS 触发策略 —— 未消费文本长度达到阈值时触发分段。
 * <p>
 * 长文本兜底策略：当 LLM 输出无标点或标点稀疏（如代码块、长 URL）时，避免文本无限累积导致首音延迟过大。 通常作为
 * {@link CompositeTtsTriggerPolicy} 的子策略与 {@link SentenceBoundaryTtsTriggerPolicy} 组合使用。
 * </p>
 * <p>
 * <b>触发条件</b>（{@link #shouldTrigger}）：未消费文本长度
 * {@code (textBuffer.length() - consumedOffset) ≥ threshold} 时触发分段。
 * <p>
 * <b>软边界回退</b>：从阈值位置向左回退，优先切在最近的逗号/顿号/分号/空格/换行等软边界处， 避免把词语拦腰切断（"无标点长句恰好 50 字"
 * 时硬切会切在词中间，播报突兀）。 回退下限为阈值的一半：找不到软边界时才在阈值处硬切。
 * </p>
 * <p>
 * <b>尾部强制触发</b>（{@link #forceTrigger}）：与 {@link #shouldTrigger} 同语义 —— 只要有未消费文本即触发
 * （forceTrigger 不受 threshold 约束，确保收尾文本不丢）。
 * </p>
 *
 * @param threshold 触发分段的未消费文本长度阈值（字符数，&gt; 0)
 */
public record LengthThresholdTtsTriggerPolicy(int threshold) implements TtsTriggerPolicy {

	/** 默认长度阈值：50 字（对齐设计文档 7.2 节建议值） */
	public static final int DEFAULT_THRESHOLD = 50;

	/** 软边界字符：兜底切分时优先切在这些字符之后，避免切在词语中间 */
	private static final String SOFT_BOUNDARIES = "，,、；; \t\n";

	/**
	 * 创建默认配置的策略实例（threshold=50）。
	 */
	public LengthThresholdTtsTriggerPolicy() {
		this(DEFAULT_THRESHOLD);
	}

	/**
	 * 紧凑构造器：校验 threshold 合法性。
	 * @param threshold 长度阈值，必须 &gt; 0
	 * @throws IllegalArgumentException threshold ≤ 0 时抛出
	 */
	public LengthThresholdTtsTriggerPolicy {
		if (threshold <= 0) {
			throw new IllegalArgumentException("threshold 必须大于 0: " + threshold);
		}
	}

	@Override
	public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
		if (consumedOffset < 0 || consumedOffset >= textBuffer.length()) {
			return Optional.empty();
		}
		int unconsumedLen = textBuffer.length() - consumedOffset;
		if (unconsumedLen < threshold) {
			return Optional.empty();
		}
		// 长度达标：软边界回退 —— 从阈值处向左找最近的软边界（逗号/顿号/分号/空白），
		// 切在其后，避免把词语拦腰切断；找不到（阈值一半范围内无软边界）才硬切
		int hardEnd = consumedOffset + threshold;
		int softFloor = consumedOffset + threshold / 2;
		int cutEnd = hardEnd;
		for (int j = hardEnd - 1; j > softFloor; j--) {
			if (SOFT_BOUNDARIES.indexOf(textBuffer.charAt(j)) >= 0) {
				cutEnd = j + 1;
				break;
			}
		}
		String segmentText = textBuffer.substring(consumedOffset, cutEnd);
		return Optional.of(new TtsSegment(segmentText, cutEnd));
	}

	@Override
	public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
		if (consumedOffset < 0 || consumedOffset >= textBuffer.length()) {
			return Optional.empty();
		}
		String remaining = textBuffer.substring(consumedOffset);
		if (remaining.isBlank()) {
			return Optional.empty();
		}
		return Optional.of(new TtsSegment(remaining, textBuffer.length()));
	}

}
