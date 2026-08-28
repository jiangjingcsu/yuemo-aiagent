package com.yuemo.ai.chat.domain.port.asr;

/**
 * ASR 服务提供者端口 -- 可插拔的多 provider 抽象。
 * <p>
 * 每个实现对接一个 ASR 服务（如阿里云 DashScope Paraformer、百度语音识别等）， 由 {@code AsrProviderFactory} 根据
 * {@code AsrProviderDefinition.type()} 创建对应实例。
 * </p>
 * <p>
 * 同步阻塞语义：传入音频文件 URL，返回转录后的文本， 失败时抛 {@link IllegalStateException}。 对齐
 * {@link com.yuemo.ai.chat.domain.port.tts.TtsProvider} 的回调模式但采用同步返回（ASR 一次请求即返回完整结果）。
 * </p>
 */
public interface AsrProvider {

	/**
	 * 同步转录音频文件为文字。
	 * @param request 转录请求（音频 URL）
	 * @param modelKey 模型标识（匹配 {@code AsrProviderDefinition.models} Map 的 key）， provider
	 * 据此从 {@code TtsModelDefinition.params()} 取转录参数；为 null 时取 provider 内第一个模型兜底
	 * @return 转录后的完整文本
	 * @throws IllegalStateException API Key 未配置 / 模型不存在 / 转录失败等
	 */
	String transcribe(AsrRequest request, String modelKey);

}