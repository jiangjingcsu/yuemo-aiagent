package com.yuemo.ai.chat.infrastructure.tts.factory;

import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequesterFactory;
import com.yuemo.ai.chat.infrastructure.tts.registry.TtsProviderRegistry;
import com.yuemo.ai.chat.infrastructure.tts.requester.NoOpTtsRequester;
import com.yuemo.ai.chat.infrastructure.tts.requester.ProviderBackedTtsRequester;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * TTS 合成请求器工厂实现 —— 依据 per-session TTS 开关与 provider 能力创建 requester 实例。
 * <p>
 * TTS 开关是 per-session 配置（{@code sessionTtsEnabled}），由调用方（Orchestrator）传入：
 * </p>
 * <ul>
 * <li>{@code 会话 TTS 关闭 或 无可用 provider} → {@link NoOpTtsRequester}（{@code synthesize}
 * 零开销空实现）</li>
 * <li>{@code 会话 TTS 开启 且 有可用 provider} → {@link ProviderBackedTtsRequester}（调
 * TtsProviderRegistry 发起真实合成）</li>
 * </ul>
 *
 * <p>
 * <b>单例注入 vs 每 turn 构造</b>：ProviderBackedTtsRequester 通过
 * {@code TtsSegmentRequest.context()} 显式传递 per-turn 合成上下文（workspace/session/turn/step），无
 * per-turn 状态，工厂返回同一单例 bean。 每 turn 创建会产生不必要的 GC 压力，设计文档 NoOp 统一代码路径目标也已通过显式传参方式达成。
 * </p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DefaultTtsRequesterFactory implements TtsRequesterFactory {

	private final ProviderBackedTtsRequester providerBackedRequester;

	private final TtsProviderRegistry providerRegistry;

	@Override
	public TtsRequester create(boolean sessionTtsEnabled) {
		if (!sessionTtsEnabled || !providerRegistry.hasProviders()) {
			// 会话 TTS 关闭或未配置 provider：返回 NoOp 实现，Handler 无感知，代码路径统一
			return NoOpTtsRequester.INSTANCE;
		}
		return providerBackedRequester;
	}

}