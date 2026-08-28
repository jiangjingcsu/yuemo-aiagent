package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;

/**
 * TTS 合成请求端口 —— 发起一次 TTS 合成并通过回调异步返回音频流。
 * <p>
 * 由 {@code MessageStreamHandler} 在 {@link TtsTriggerPolicy} 触发后调用，
 * infrastructure 层提供具体实现（调 TTS API + 写音频文件 + 生成 audioRef）。
 * TTS 禁用时返回 NoOp 实现（{@code synthesize} 不执行任何操作）。
 * </p>
 * <p>
 * <b>异步语义</b>：本方法立即返回，不阻塞 LLM 文本流；合成结果通过 {@link TtsCallback}
 * 异步回调，多个 segment 可并发合成，回调按实际完成顺序触发。
 * </p>
 * <p>
 * <b>失败处理</b>：合成失败时通过 {@link TtsCallback#onAudioFailed} 回调通知，
 * 不抛异常到调用方（TTS 失败是降级场景，不阻断文本流）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Handler as MessageStreamHandler
 *     participant Requester as TtsRequester
 *     participant Callback as TtsCallback
 *     participant API as TTS API
 *
 *     Handler->>Requester: synthesize(TtsSegmentRequest, callback)
 *     Requester->>API: 异步发起 TTS 请求
 *     Requester-->>Handler: 立即返回（不阻塞）
 *     API-->>Requester: 流式音频 chunk
 *     Requester->>Callback: onAudioDelta(segmentId, chunk)
 *     API-->>Requester: 合成完成
 *     Requester->>Callback: onAudioEnd(segmentId, TtsSegmentMeta)
 *     Note over Callback: 转调 Session.completeAudio 产出 AudioEnded
 * ```
 * @formatter:on
 */
public interface TtsRequester {

	/** 取消错误码 —— 用户打断导致的 TTS 合成取消（区别于通用合成失败） */
	String CANCELLED_ERROR_CODE = "tts_cancelled_by_interrupt";

	/**
	 * NoOp 单例 -- 不执行任何合成与取消。
	 * <p>
	 * subagent 场景使用：TTS 只对 main agent 输出，subagent 不做语音转化， 避免异步回调在 session 清理后到达导致
	 * EventBus 映射缺失异常。Handler 持有此实例时 {@link #synthesize} 零开销返回， 不产生任何音频回调。
	 * </p>
	 */
	TtsRequester NO_OP = new TtsRequester() {
		@Override
		public void synthesize(TtsSegmentRequest request, TtsCallback callback) {
		}

		@Override
		public void cancelSegment(SegmentId segmentId) {
		}

		@Override
		public void cancelAllForAggregate(String aggregateId) {
		}

		@Override
		public String audioFormat() {
			// TTS 禁用，无实际音频格式
			return null;
		}
	};

	/**
	 * 发起一次 TTS 合成。
	 * <p>
	 * 本方法立即返回，合成结果通过 {@code callback} 异步回调。同一 step 内可并发发起多个 segment 的合成，回调按实际完成顺序触发。
	 * </p>
	 * @param request 合成请求（含 segmentId / text）
	 * @param callback 合成结果回调（音频增量 / 完成 / 失败）
	 */
	void synthesize(TtsSegmentRequest request, TtsCallback callback);

	/**
	 * 取消单个 in-flight 合成段。
	 * <p>
	 * 中断合成线程并让 provider 抛中断异常，触发 {@link TtsCallback#onAudioFailed} 闭合事件。 对已完成的段是无操作。
	 * </p>
	 * @param segmentId 分段 ID
	 */
	void cancelSegment(SegmentId segmentId);

	/**
	 * 取消指定聚合根下所有 in-flight 合成段（打断场景批量取消）。
	 * <p>
	 * aggregateId 由
	 * {@link com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext#aggregateId()} 提供
	 * （会话场景为 sessionId.value()，语音场景为 callId.value()）。
	 * </p>
	 * @param aggregateId 聚合根 ID 字符串
	 */
	void cancelAllForAggregate(String aggregateId);

	/**
	 * 当前将产出的音频格式（扩展名，不含点前缀，如 "mp3"/"wav"/"aiff"）。
	 * <p>
	 * 由 requester 实现据默认 TTS provider 的真实输出格式返回，供 {@code MessageStreamHandler} 写入
	 * {@code AudioStarted} 事件，前端据此直接确定音频 MIME 类型，无需再靠字节前缀嗅探。 TTS 禁用（NoOp）时返回
	 * {@code null}（此时不会产出 AudioStarted）。
	 * </p>
	 * @return 音频格式标识（小写扩展名），TTS 禁用时为 {@code null}
	 */
	String audioFormat();

}
