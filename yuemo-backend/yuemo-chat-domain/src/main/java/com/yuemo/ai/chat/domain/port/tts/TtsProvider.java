package com.yuemo.ai.chat.domain.port.tts;

/**
 * TTS 服务提供者端口 -- 可插拔的多 provider 抽象。
 * <p>
 * 每个实现对接一个 TTS 服务（如阿里云 DashScope CosyVoice、Edge-TTS 等）， 由 {@code TtsProviderFactory} 根据
 * {@code TtsProviderDefinition.type()} 创建对应实例。
 * </p>
 * <p>
 * 采用回调模式（{@link TtsAudioConsumer}），不引入 Reactor 到 domain 层， 对齐
 * {@link com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor} 的 Consumer 模式。
 * </p>
 */
public interface TtsProvider {

	/**
	 * 流式合成文本为语音。
	 * <p>
	 * 调用方（生产路径 {@code ProviderBackedTtsRequester}、设置页测试路径
	 * {@code TtsStreamingService.synthesize}） 在切句后逐句调用本方法， provider 异步回调
	 * {@link TtsAudioConsumer} 推送音频块。
	 * </p>
	 * <p>
	 * <b>回调契约</b>：按 {@link TtsAudioConsumer} 约定，{@code onChunk} 必须推送本段全部产出字节、
	 * {@code onComplete} 恰好一次、{@code onError} 与 {@code onComplete} 互斥。provider 不得在
	 * {@code onComplete} 后再补推 {@code onChunk}。
	 * </p>
	 * @param request 合成请求（文本）
	 * @param modelKey 模型标识（匹配 {@code TtsProviderDefinition.models} Map 的 key）， provider
	 * 据此从 {@code TtsModelDefinition.params()} 取合成参数；为 null 时取 provider 内第一个模型兜底
	 * @param consumer 音频块回调
	 */
	void synthesize(TtsSynthesisRequest request, String modelKey, TtsAudioConsumer consumer);

	/**
	 * 本 provider 合成产出的音频格式（扩展名，不含点前缀，如 "mp3"/"wav"/"aiff"）。
	 * <p>
	 * 供调用方（TtsRequester）决定落盘文件的真实扩展名与时长估算方式 —— 后端不再硬编码 mp3。 默认返回 "mp3"（对齐现有
	 * DashScope/Baidu/Volcengine 的输出格式）， 需要输出其他格式的 provider （如系统播报输出 wav/aiff）覆盖本方法。
	 * </p>
	 * @param modelKey 模型标识（与 {@link #synthesize} 的 modelKey 一致），provider 可据此返回不同模型的格式
	 * @return 音频格式标识（小写，如 "mp3"、"wav"、"aiff"）
	 */
	default String audioFormat(String modelKey) {
		return "mp3";
	}

	/**
	 * 环境自检 -- 判断当前部署环境是否真正支持本 provider。
	 * <p>
	 * 默认返回"支持"；依赖外部运行时（如 edge-tts 命令行已安装）的 provider 应覆盖本方法， 在合成前探测前置条件，不支持时返回原因 +
	 * 安装引导，供接口层返回前端展示。
	 * </p>
	 * @return 自检结果（supported + 原因 + 引导）
	 */
	default TtsProviderSupport checkSupport() {
		return TtsProviderSupport.ok();
	}

}
