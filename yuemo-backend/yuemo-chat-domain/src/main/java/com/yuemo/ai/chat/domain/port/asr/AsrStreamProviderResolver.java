package com.yuemo.ai.chat.domain.port.asr;

/**
 * 流式 ASR Provider 解析端口 —— 解析当前默认的流式 ASR provider 与模型 key。
 * <p>
 * 语音模式（{@code VoiceCallOrchestrator}）在每次 {@code transcribe} 前需要拿到<b>当前配置</b>的默认 流式 ASR
 * provider 实例与对应模型 key。AsrStreamProvider 由 infra 层按 provider 定义动态创建（
 * {@code AsrStreamProviderFactory}），无单例 bean，故本端口将"解析当前默认 provider + 模型 key"收敛为 domain
 * 层契约，供 application 层编排器调用，避免 application 层直接依赖 infra 实现。
 * </p>
 * <p>
 * <b>无权配置校验兜底</b>：ASR 未启用、未配置 defaultModel 或默认 provider 不存在时，实现方应抛
 * {@link IllegalStateException} 快速失败（fast-fail 原则），由调用方（Orchestrator）在 receiveUtterance
 * 时暴露给前端。
 * </p>
 *
 * @author yuemo
 */
public interface AsrStreamProviderResolver {

	/**
	 * 解析当前默认的流式 ASR provider 实例。
	 * @return 当前默认流式 ASR provider（非 null）
	 * @throws IllegalStateException ASR 未启用 / 未配置 defaultModel / 默认 provider 不存在
	 */
	AsrStreamProvider resolveStreamProvider();

	/**
	 * 解析当前默认 ASR 模型 key（匹配 {@code AsrProviderDefinition.models} Map 的 key）。
	 * @return 默认模型 key，未配置 defaultModel 时返回 null
	 */
	String resolveDefaultModelKey();

}