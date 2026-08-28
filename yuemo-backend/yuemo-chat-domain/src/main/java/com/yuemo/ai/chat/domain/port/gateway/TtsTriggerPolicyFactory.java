package com.yuemo.ai.chat.domain.port.gateway;

/**
 * TTS 触发策略工厂端口 —— 创建策略实例。
 * <p>
 * 由 application 层 {@code ChatStreamOrchestrator} 在 turn 启动时调用，注入到 per-step 的
 * {@code MessageStreamHandler}。infrastructure 层提供实现，根据 per-session TTS 开关
 * （{@code sessionTtsEnabled}）与是否有可用 provider 选择返回 NoOp 或具体策略（组合策略）。
 * </p>
 * <p>
 * <b>TTS 禁用统一代码路径</b>：实现内部依据 per-session 开关判断，禁用时返回 NoOp 实现 （{@code shouldTrigger} 永远返回
 * {@code Optional#empty()}），Handler 无感知，代码路径统一。
 * </p>
 */
public interface TtsTriggerPolicyFactory {

	/**
	 * 创建触发策略实例。
	 * @param sessionTtsEnabled 本会话 TTS 播放开关（per-session，默认关闭）
	 * @return 触发策略实例（非 null）
	 */
	TtsTriggerPolicy create(boolean sessionTtsEnabled);

}