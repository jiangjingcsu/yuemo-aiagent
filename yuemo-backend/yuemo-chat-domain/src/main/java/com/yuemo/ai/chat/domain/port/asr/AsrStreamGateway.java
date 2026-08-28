package com.yuemo.ai.chat.domain.port.asr;

/**
 * 双向流式 ASR 网关端口 —— 语音模式「边说边上屏」专用。
 * <p>
 * 与一次性 {@link AsrStreamProvider#transcribe}（完整音频投递）不同，本端口支持真双向流式： 调用方 {@code open} 后拿到
 * {@link AsrStreamSession}，可逐帧推音频、收实时 partial、发结束包。 前端通过后端 WebSocket 转发到本端口，实现边说边上屏。
 * </p>
 * <p>
 * 目前仅火山 v3（WebSocket 双向）支持；其余 provider 前端继续走一次性转写链路。
 * </p>
 */
public interface AsrStreamGateway {

	/**
	 * 打开一条双向流式转写会话。
	 * @param providerKey provider 标识（如 "volcengine"）
	 * @param modelKey 模型标识（对应 provider 下 models 的 key）
	 * @param listener 识别事件监听（partial/final/error）
	 * @return 流式会话句柄（供推片/结束/关闭）
	 */
	AsrStreamSession open(String providerKey, String modelKey, AsrEventListener listener);

}