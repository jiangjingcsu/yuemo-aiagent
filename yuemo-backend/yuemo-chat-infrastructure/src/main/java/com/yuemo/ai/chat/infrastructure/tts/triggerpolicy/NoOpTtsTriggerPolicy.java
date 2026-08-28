package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

/**
 * TTS 触发策略空实现 —— TTS 禁用时由工厂返回此实例，所有方法返回 {@link Optional#empty()}。
 * <p>
 * 单例模式，所有 turn 共享同一个实例（无状态）。{@code MessageStreamHandler} 持有此实例时
 * {@code tryTriggerTts}/{@code forceTriggerTts} 均无效果，等同于不触发 TTS 合成，代码路径与启用 TTS 时统一。
 * </p>
 */
public final class NoOpTtsTriggerPolicy implements TtsTriggerPolicy {

	/** 单例实例（无状态，全局共享） */
	public static final NoOpTtsTriggerPolicy INSTANCE = new NoOpTtsTriggerPolicy();

	private NoOpTtsTriggerPolicy() {
	}

	@Override
	public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
		return Optional.empty();
	}

	@Override
	public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
		return Optional.empty();
	}

}
