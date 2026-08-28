package com.yuemo.ai.chat.infrastructure.tts.requester;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.port.gateway.TtsCallback;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;

/**
 * TTS 合成请求器空实现 —— TTS 禁用时由工厂返回此实例，{@link #synthesize} 不执行任何操作。
 * <p>
 * 单例模式，所有 turn 共享同一个实例（无状态）。{@code MessageStreamHandler} 持有此实例时 TTS 触发分段后调用
 * {@code synthesize} 不产生任何音频回调，等同于不合成音频，代码路径与启用 TTS 时统一。
 * </p>
 * <p>
 * <b>不调 callback</b>：TTS 禁用时 {@code AudioStarted} 已由 Handler 产出（live 事件）， 但本实现不回调
 * {@code onAudioEnd/onAudioFailed}，意味着不会有对应的 durable {@code AudioEnded/AudioFailed} 事件闭合。
 * 这是约定行为 —— TTS 禁用场景下 Handler 不应产出 {@code AudioStarted}（NoOp policy 已拦截 shouldTrigger 与
 * forceTrigger），故不会进入 synthesize 路径。
 * </p>
 */
public final class NoOpTtsRequester implements TtsRequester {

	/** 单例实例（无状态，全局共享） */
	public static final NoOpTtsRequester INSTANCE = new NoOpTtsRequester();

	private NoOpTtsRequester() {
	}

	@Override
	public void synthesize(TtsSegmentRequest request, TtsCallback callback) {
		// noop：TTS 禁用，不执行任何合成
	}

	@Override
	public void cancelSegment(SegmentId segmentId) {
		// noop：TTS 禁用，无 in-flight 合成可取消
	}

	@Override
	public void cancelAllForAggregate(String aggregateId) {
		// noop：TTS 禁用，无聚合根下的合成可取消
	}

	@Override
	public String audioFormat() {
		// TTS 禁用，无实际音频格式（NoOp policy 不会产出 AudioStarted）
		return null;
	}

}
