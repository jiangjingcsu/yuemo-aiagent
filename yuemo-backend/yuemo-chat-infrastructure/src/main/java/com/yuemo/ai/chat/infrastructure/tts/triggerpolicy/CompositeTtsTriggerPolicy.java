package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

/**
 * 组合 TTS 触发策略 —— 多个子策略任一命中即触发，推荐作为默认策略。
 * <p>
 * 典型组合：{@link SentenceBoundaryTtsTriggerPolicy}（自然分段） +
 * {@link LengthThresholdTtsTriggerPolicy} （长文本兜底）。句末标点优先（更自然的分段边界），长度阈值兜底（避免无标点文本无限累积）。
 * </p>
 * <p>
 * <b>触发逻辑</b>：{@link #shouldTrigger} 与 {@link #forceTrigger} 均按子策略顺序依次调用， 返回第一个非
 * {@link Optional#empty()} 的结果。子策略顺序即优先级 —— 排在前面的策略先评估。
 * </p>
 * <p>
 * <b>不可变</b>：子策略列表在构造时做不可变拷贝（{@link List#copyOf}），运行时不可修改。
 * </p>
 *
 * @param policies 子策略列表（非 null、非空，按优先级排序）
 */
public record CompositeTtsTriggerPolicy(List<TtsTriggerPolicy> policies) implements TtsTriggerPolicy {

	/**
	 * 紧凑构造器：校验子策略列表非空且无 null 元素，做不可变拷贝。
	 * @param policies 子策略列表
	 * @throws NullPointerException policies 为 null 或含 null 元素时抛出
	 * @throws IllegalArgumentException policies 为空列表时抛出
	 */
	public CompositeTtsTriggerPolicy {
		if (policies == null) {
			throw new NullPointerException("policies 不能为空");
		}
		if (policies.isEmpty()) {
			throw new IllegalArgumentException("policies 不能为空列表");
		}
		policies = List.copyOf(policies);
	}

	@Override
	public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
		for (TtsTriggerPolicy policy : policies) {
			Optional<TtsSegment> seg = policy.shouldTrigger(textBuffer, consumedOffset);
			if (seg.isPresent()) {
				return seg;
			}
		}
		return Optional.empty();
	}

	@Override
	public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
		for (TtsTriggerPolicy policy : policies) {
			Optional<TtsSegment> seg = policy.forceTrigger(textBuffer, consumedOffset);
			if (seg.isPresent()) {
				return seg;
			}
		}
		return Optional.empty();
	}

}
