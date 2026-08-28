package com.yuemo.ai.chat.domain.port.tts;

/**
 * TTS 音频块回调接口 —— provider 合成产出的统一回调契约。
 * <p>
 * 由 {@link TtsProvider#synthesize} 的调用方实现（生产路径为 {@code ProviderBackedTtsRequester}，
 * 设置页测试路径为 {@code TtsStreamingService.synthesize}），provider 在合成过程中回调本接口推送音频字节。
 * </p>
 * <p>
 * <b>契约约束（provider 必须遵守）</b>：
 * </p>
 * <ul>
 * <li>{@link #onChunk}：<b>必须推送本段合成的全部产出字节</b>（整句合成时一次推送完整字节，流式合成时多次推送直至完整）， 不得遗漏，也不得在
 * {@link #onComplete} 后再补推。</li>
 * <li>{@link #onComplete}：合成成功时回调<b>恰好一次</b>，且在所有 {@link #onChunk} 之后调用，表示该段已闭合。</li>
 * <li>{@link #onError}：合成失败时回调，与 {@link #onComplete} <b>互斥</b>（二者只触发其一）。</li>
 * </ul>
 * <p>
 * 该契约是统一的，调用方据此把「音频增量 -> 落盘 + 事件推送」与「闭合/失败」标准化，避免为单个 provider 打补丁（如补推
 * onChunk）。{@code onChunk} 已推送全部字节的前提下，调用方无需额外的冗余推送补偿。
 * </p>
 */
public interface TtsAudioConsumer {

	/** 音频块到达（二进制数据）-- 必须推送该段全部产出字节 */
	void onChunk(byte[] audioData);

	/** 合成完成（所有音频块已推送，恰好一次） */
	void onComplete();

	/** 合成失败（与 {@link #onComplete} 互斥） */
	void onError(Throwable error);

}
