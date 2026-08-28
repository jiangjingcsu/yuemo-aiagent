package com.yuemo.ai.chat.infrastructure.tts.factory;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.TtsSettings;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicyFactory;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;
import com.yuemo.ai.chat.infrastructure.tts.triggerpolicy.CompositeTtsTriggerPolicy;
import com.yuemo.ai.chat.infrastructure.tts.triggerpolicy.FullTextTtsTriggerPolicy;
import com.yuemo.ai.chat.infrastructure.tts.triggerpolicy.LengthThresholdTtsTriggerPolicy;
import com.yuemo.ai.chat.infrastructure.tts.triggerpolicy.NoOpTtsTriggerPolicy;
import com.yuemo.ai.chat.infrastructure.tts.triggerpolicy.SentenceBoundaryTtsTriggerPolicy;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * TTS 触发策略工厂实现 —— 依据 per-session TTS 开关与分段策略配置创建策略实例。
 * <p>
 * TTS 开关是 per-session 配置（{@code sessionTtsEnabled}），由调用方（Orchestrator）传入：
 * </p>
 * <ul>
 * <li>{@code 会话 TTS 关闭 或 无可用 provider} → {@link NoOpTtsTriggerPolicy}（所有方法返回空 Optional）</li>
 * <li>{@code 会话 TTS 开启 + FULL_TEXT} → {@link FullTextTtsTriggerPolicy}（全量收齐后播）</li>
 * <li>{@code 会话 TTS 开启 + STREAMING（默认）} → {@link CompositeTtsTriggerPolicy}（句末标点 + 长度阈值组合，句末优先）</li>
 * </ul>
 *
 * <p>
 * 分段策略由 {@code TtsSettings.triggerPolicy} 全局配置驱动（可插拔，见设计文档 八），
 * 未配置时默认流式分段（句末标点优先 + 长度阈值兜底）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["create(sessionTtsEnabled)"] --> B{"会话 TTS 开启 且有 provider?"}
 *     B -- 否 --> C["NoOpTtsTriggerPolicy"]
 *     B -- 是 --> D{"triggerPolicy==FULL_TEXT?"}
 *     D -- 是 --> E["FullTextTtsTriggerPolicy"]
 *     D -- 否 --> F["CompositeTtsTriggerPolicy(sentence, length)"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class DefaultTtsTriggerPolicyFactory implements TtsTriggerPolicyFactory {

	private final TtsProviderRegistry providerRegistry;

	public DefaultTtsTriggerPolicyFactory(TtsProviderRegistry providerRegistry) {
		this.providerRegistry = providerRegistry;
	}

	@Override
	public TtsTriggerPolicy create(boolean sessionTtsEnabled) {
		if (!sessionTtsEnabled || !providerRegistry.hasProviders()) {
			// 会话 TTS 关闭或未配置 provider：返回 NoOp 实现，Handler 无感知，代码路径统一
			return NoOpTtsTriggerPolicy.INSTANCE;
		}
		// 分段策略由 TtsSettings.triggerPolicy 全局配置驱动（可插拔）
		if (providerRegistry.currentSettings() != null && providerRegistry.currentSettings().isFullTextPolicy()) {
			return FullTextTtsTriggerPolicy.INSTANCE;
		}
		return createComposite();
	}

	/**
	 * 创建组合策略（句末标点优先 + 长度阈值兜底，对齐设计文档推荐组合）。
	 * <p>
	 * 长度阈值取 {@code TtsSettings.bufferSizeChars}（用户在前端配置），为 null 或 ≤0 时使用默认值 50。
	 * </p>
	 */
	private CompositeTtsTriggerPolicy createComposite() {
		int threshold = LengthThresholdTtsTriggerPolicy.DEFAULT_THRESHOLD;
		TtsSettings settings = providerRegistry.currentSettings();
		if (settings != null && settings.bufferSizeChars() != null && settings.bufferSizeChars() > 0) {
			threshold = settings.bufferSizeChars();
		}
		return new CompositeTtsTriggerPolicy(
				List.of(new SentenceBoundaryTtsTriggerPolicy(), new LengthThresholdTtsTriggerPolicy(threshold)));
	}

}