package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

/**
 * 全量收齐后播 TTS 触发策略 —— 流式阶段不触发，LLM 输出结束时一次性触发整段文本。
 * <p>
 * 与 {@link SentenceBoundaryTtsTriggerPolicy}（流式分段）相对：{@link #shouldTrigger} 恒返回
 * {@link Optional#empty()}（不切分），{@link #forceTrigger} 把 {@code consumedOffset} 之后的全部剩余文本
 * 作为一个分段触发。体验为「整段文本收齐后再播」，语句完整、无中途停顿，但首音延迟高。
 * </p>
 * <p>
 * 由 {@code DefaultTtsTriggerPolicyFactory} 依据 {@code TtsSettings.triggerPolicy} 全局配置选择，
 * 与流式策略二选一，可插拔。
 * </p>
 */
public final class FullTextTtsTriggerPolicy implements TtsTriggerPolicy {

	/** 单例实例（无状态，全局共享） */
	public static final FullTextTtsTriggerPolicy INSTANCE = new FullTextTtsTriggerPolicy();

	private FullTextTtsTriggerPolicy() {
	}

	@Override
	public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
		// 全量策略：流式阶段不触发，等待 LLM 输出结束由 forceTrigger 一次性收尾
		return Optional.empty();
	}

	@Override
	public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
		// 边界保护：consumedOffset 越界时无剩余文本可触发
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