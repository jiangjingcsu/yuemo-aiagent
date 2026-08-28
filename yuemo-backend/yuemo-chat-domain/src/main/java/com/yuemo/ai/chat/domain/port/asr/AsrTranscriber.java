package com.yuemo.ai.chat.domain.port.asr;

import com.yuemo.ai.chat.domain.model.audio.AudioRef;

/**
 * ASR 转写器端口：把音频转写为文字。
 */
public interface AsrTranscriber {

	/**
	 * 转录音频文件为文字。
	 * @param audioRef 音频资源引用（provider 内部用 storage.loadBytes 取字节，零 HTTP）
	 * @param providerKey 指定 provider key；为 null 时用 defaultModel.provider
	 * @param modelKey 指定模型 key；为 null 时用 defaultModel.model
	 * @return 转录后的完整文本
	 */
	String transcribe(AudioRef audioRef, String providerKey, String modelKey);

	/**
	 * 转录 base64 编码的音频为文字（不经对象存储）。
	 * <p>
	 * delivery=base64 模式入口：前端直接把音频 base64 编码后推送，provider 解码后转写，省去上传对象存储的往返。
	 * </p>
	 * @param audioBase64 音频 base64 数据
	 * @param providerKey 指定 provider key；为 null 时用 defaultModel.provider
	 * @param modelKey 指定模型 key；为 null 时用 defaultModel.model
	 * @return 转录后的完整文本
	 */
	String transcribeBase64(String audioBase64, String providerKey, String modelKey);

}
