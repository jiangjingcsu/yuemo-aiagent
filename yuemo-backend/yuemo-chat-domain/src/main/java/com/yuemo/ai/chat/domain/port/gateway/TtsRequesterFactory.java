package com.yuemo.ai.chat.domain.port.gateway;

/**
 * TTS 合成请求器工厂端口 —— 创建 requester 实例。
 * <p>
 * 由 application 层 {@code ChatStreamOrchestrator} 在 turn 启动时调用，注入到 per-step 的
 * {@code MessageStreamHandler}。infrastructure 层提供实现，根据 per-session TTS 开关
 * （{@code sessionTtsEnabled}）与是否有可用 provider 选择返回 NoOp 或真实合成实现。
 * </p>
 * <p>
 * <b>TTS 禁用统一代码路径</b>：实现内部依据 per-session 开关判断，禁用时返回 NoOp 实现 （{@code synthesize}
 * 不执行任何操作），Handler 无感知，代码路径统一。
 * </p>
 */
public interface TtsRequesterFactory {

	/**
	 * 创建合成请求器实例。
	 * @param sessionTtsEnabled 本会话 TTS 播放开关（per-session，默认关闭）
	 * @return 合成请求器实例（非 null）
	 */
	TtsRequester create(boolean sessionTtsEnabled);

}