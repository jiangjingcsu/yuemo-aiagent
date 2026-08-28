package com.yuemo.ai.chat.domain.port.asr;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * 流式 ASR 回调契约。
 * <p>
 * 由 {@link AsrStreamProvider#transcribe} 在异步转写过程中回调：
 * <ul>
 * <li>{@link #onPartial}：可能多次触发，每次携带当前累积的识别文本（<b>全量替换语义</b>，非增量 delta——对齐 DashScope
 * Paraformer 的 partial 行为，前端直接替换文本框内容）</li>
 * <li>{@link #onFinal}：仅触发一次，携带最终识别文本，之后不再有回调</li>
 * <li>{@link #onFailed}：失败时触发一次，之后不再有 partial/final 回调</li>
 * </ul>
 * </p>
 */
public interface AsrStreamCallback {

	/** 增量 partial 回调（全量替换语义）。 */
	void onPartial(String partialText);

	/** 最终结果回调（仅触发一次）。 */
	void onFinal(String finalText);

	/** 失败回调（仅触发一次，之后无 partial/final）。 */
	void onFailed(ErrorInfo error);

}