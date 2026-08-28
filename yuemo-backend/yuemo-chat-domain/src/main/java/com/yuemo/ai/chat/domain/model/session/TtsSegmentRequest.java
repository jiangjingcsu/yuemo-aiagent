package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext;

/**
 * TTS 合成分段请求值对象（编排层）。
 * <p>
 * 由 {@code MessageStreamHandler} 在 {@code TtsTriggerPolicy} 触发分段后构造， 传入
 * {@code TtsRequester.synthesize(request, callback)} 发起一次异步 TTS 合成。 承载合成所需的三项核心信息： 分段 ID、
 * 待合成文本、合成上下文（workspace/session/turn/step，用于音频文件落盘路径）。
 * </p>
 * <p>
 * 音色与音频格式不在此对象中 -- TTS 开关与合成参数均由全局 {@code TtsProviderRegistry} 按 defaultModel 决定， 不随某个
 * session/agent 变化。
 * </p>
 *
 * @param segmentId 分段 ID（全局唯一，用于关联 AudioStarted/AudioDelta/AudioEnded 回调与非空）
 * @param text 待合成文本（非空非 blank）
 * @param context 合成上下文（含 workspace/session/turn/step，用于音频文件落盘路径）
 */
public record TtsSegmentRequest(SegmentId segmentId, String text, TtsSynthesisContext context) {

	public TtsSegmentRequest {
		Objects.requireNonNull(segmentId, "segmentId 不能为空");
		requireNonBlank(text, "text");
		Objects.requireNonNull(context, "context 不能为空");
	}

	private static String requireNonBlank(String value, String fieldName) {
		Objects.requireNonNull(value, fieldName + " 不能为空");
		if (value.isBlank()) {
			throw new IllegalArgumentException(fieldName + " 不能为空白");
		}
		return value;
	}

}
