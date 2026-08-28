package com.yuemo.ai.chat.domain.port.asr;

/**
 * 双向流式 ASR 会话句柄。
 * <p>
 * 由 {@link AsrStreamGateway#open} 返回，调用方通过本句柄逐帧推音频、发结束包、关闭会话。
 * </p>
 */
public interface AsrStreamSession {

	/**
	 * 推一帧音频（audio only request 正包）。
	 * @param chunk 音频字节（PCM s16le，单声道 16k，约 200ms/包）
	 */
	void sendAudio(byte[] chunk);

	/**
	 * 发送结束包（负包），触发服务端返回最终结果。之后不再发送音频。
	 */
	void sendAudioEnd();

	/**
	 * 关闭会话（幂等）。
	 */
	void close();

}