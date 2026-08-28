package com.yuemo.ai.chat.domain.port.asr;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

/**
 * 双向流式 ASR 识别事件监听器。
 * <p>
 * 由 {@link AsrStreamGateway#open} 建立会话后，火山 v3 等双向 provider 的识别结果经本监听器回调：
 * <ul>
 * <li>{@link #onPartial}：可多次触发，携带当前累积的识别文本（<b>全量替换语义</b>，前端直接替换上屏）</li>
 * <li>{@link #onFinal}：仅触发一次，携带最终确定文本，之后不再有回调</li>
 * <li>{@link #onError}：失败时触发一次，之后无 partial/final 回调</li>
 * </ul>
 * </p>
 */
public interface AsrEventListener {

	/** 增量 partial 回调（全量替换语义）。 */
	void onPartial(String partialText);

	/** 最终结果回调（仅触发一次）。 */
	void onFinal(String finalText);

	/** 失败回调（仅触发一次，之后无 partial/final）。 */
	void onError(ErrorInfo error);

}