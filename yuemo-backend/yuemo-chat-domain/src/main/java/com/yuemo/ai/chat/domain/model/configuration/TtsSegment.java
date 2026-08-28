package com.yuemo.ai.chat.domain.model.configuration;

/**
 * TTS 配置功能段枚举（独立于 {@link ConfigSegment}）。
 * <p>
 * TTS 段原为 {@code ConfigSegment.TTS}，已拆出为独立枚举，使 TTS 配置体系与 LLM/业务配置体系
 * （ConfigSegment）彻底解耦。TTS 段的读写路由由本枚举标识， Controller 通过 {@code /api/config/tts} 路径访问。
 * </p>
 * <p>
 * TTS 段无标量字段元数据（providers/defaultProvider/enabled 各为整体替换的复杂对象）， 故无 metadataGroup 概念；无 yml
 * 默认值，不走 {@code BusinessConfigHolder} 合并。
 * </p>
 */
public enum TtsSegment {

	/** TTS 段（providers + defaultProvider + enabled + bufferSizeChars，复杂对象无标量元数据） */
	TTS("tts");

	private final String segmentPath;

	TtsSegment(String segmentPath) {
		this.segmentPath = segmentPath;
	}

	/** URL 路径段名（如 "tts"） */
	public String segmentPath() {
		return segmentPath;
	}

}
