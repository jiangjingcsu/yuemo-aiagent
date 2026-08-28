package com.yuemo.ai.chat.domain.port.asr;

import com.yuemo.ai.chat.domain.model.audio.AudioRef;

/**
 * ASR 转写请求，携带音频资源引用或 base64 数据。
 * <p>
 * 两种模式：
 * <ul>
 * <li>url 模式：{@code audioRef} 非空，{@code audioBase64} 为 null——音频已上传对象存储，provider 通过
 * objectKey 取字节或拉 publicUrl</li>
 * <li>base64 模式：{@code audioRef} 为 null，{@code audioBase64} 非空——前端直接 base64 编码推送，provider
 * 不经对象存储</li>
 * </ul>
 * </p>
 *
 * @param audioRef 音频资源引用（delivery=url 模式非空）
 * @param audioBase64 音频 base64 数据（delivery=base64 模式非空）
 */
public record AsrRequest(AudioRef audioRef, String audioBase64) {

	public AsrRequest {
		// audioRef 与 audioBase64 至少一个非空（互斥模式校验，对齐 MediaRef）
		if (audioRef == null && (audioBase64 == null || audioBase64.isBlank())) {
			throw new IllegalArgumentException("audioRef 与 audioBase64 不能同时为空");
		}
	}

	/** url 模式构造（audioRef 非空，audioBase64 为 null） */
	public static AsrRequest ofRef(AudioRef audioRef) {
		return new AsrRequest(audioRef, null);
	}

	/** base64 模式构造（audioRef 为 null，audioBase64 非空） */
	public static AsrRequest ofBase64(String audioBase64) {
		return new AsrRequest(null, audioBase64);
	}

}
