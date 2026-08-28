package com.yuemo.ai.chat.domain.port.tts;

import java.util.Map;

/**
 * TTS 文本合成端口 -- 设置页「测试播放」的同步合成 TTS 依赖。
 * <p>
 * <b>体系定位</b>：生产路径的 TTS 推送统一收敛到 {@code TtsRequester}（流式合成 + 回调事件），
 * 本端口仅承担<b>同步合成</b>（设置页测试播放，返回完整音频字节）与<b>环境自检</b>（provider 支持性探测）， 不再承担生产流式推动作（原
 * {@code start}/{@code TtsStream} 流式路径已删除，避免双路径混乱）。
 * </p>
 * <p>
 * {@link #synthesize} 走与生产路径相同的 {@code TtsStreamingService} 实现（包括切句逻辑），确保测试与生产路径一致。
 * </p>
 */
public interface TtsTextSink {

	/**
	 * 同步合成文本为语音（设置页测试播放使用）。
	 * <p>
	 * 走与生产路径相同的实现（包括句子切分），确保测试与生产路径一致。 指定 providerKey/modelKey 时可覆盖默认 provider/model；均传
	 * null 时使用 defaultModel。
	 * </p>
	 * @param text 待合成文本
	 * @param providerKey 指定 provider key；为 null 时使用 defaultModel.provider
	 * @param modelKey 指定模型 key；为 null 时使用 defaultModel.model
	 * @return 完整音频字节
	 * @throws IllegalStateException provider 未配置 / 合成失败等
	 */
	byte[] synthesize(String text, String providerKey, String modelKey);

	/**
	 * 获取所有已配置 TTS provider 的环境自检结果（设置页展示"是否支持 + 原因 + 引导"）。
	 * @return Map<providerKey, 自检结果>
	 */
	Map<String, TtsProviderSupport> checkAllSupport();

}
