package com.yuemo.ai.chat.domain.port.tts;

/**
 * TTS Provider 环境自检结果值对象。
 * <p>
 * 用于「前端选择 provider 前/测试播放前」判断当前环境是否真正支持该 provider（如 edge-tts 需要命令行已安装）。
 * 不支持时携带原因与给用户的安装引导，由接口层序列化返回前端展示。
 * </p>
 *
 * @param supported 当前环境是否支持本 provider
 * @param reason 不支持的原因（supported=true 时为 null）
 * @param guidance 给用户的解决/安装引导（supported=true 时为 null）
 */
public record TtsProviderSupport(boolean supported, String reason, String guidance) {

	/** 环境支持时的便捷构造 */
	public static TtsProviderSupport ok() {
		return new TtsProviderSupport(true, null, null);
	}

	/** 环境不支持时的便捷构造（原因 + 引导） */
	public static TtsProviderSupport fail(String reason, String guidance) {
		return new TtsProviderSupport(false, reason, guidance);
	}

}