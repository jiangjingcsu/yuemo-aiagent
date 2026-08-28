package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;

/**
 * 压缩回调接口（domain port）。
 * <p>
 * 由 {@link com.yuemo.ai.chat.domain.model.context.ChatContext} 在压缩过程中回调， 供 infra 层（如
 * {@code CompactingToolCallingAdvisor}）实现并推送 SSE 事件（CompactionStarted/Ended）。 这样
 * ChatContext 不依赖任何事件类型，保持 domain 纯粹性。
 * </p>
 *
 * <p>
 * 回调时序：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant CC as ChatContext
 *     participant CB as CompactionCallbacks
 *     participant Impl as Advisor 实现
 *     participant Sink as SSE 事件流
 *
 *     CC->>CB: onStarted(compactionId)
 *     CB->>Impl: 推 CompactionStarted
 *     Impl->>Sink: 事件落盘+推送
 *
 *     CC->>CB: onEnded(summary, tailStartSeq)
 *     CB->>Impl: 推 CompactionEnded
 *     Impl->>Sink: 事件落盘+投影器 seq 截断
 * ```
 * @formatter:on
 */
public interface CompactionCallbacks {

	/**
	 * 压缩开始回调（确认需要压缩、在调用 LLM 之前触发）。
	 * <p>
	 * 实现方应推送 {@code CompactionStarted} 事件。
	 * </p>
	 * @param compactionId 本次压缩产出的消息 ID（用于后续 CompactionEnded）
	 */
	void onStarted(CompactionId compactionId);

	/**
	 * 压缩结束回调。
	 * <p>
	 * 实现方应推送 {@code CompactionEnded} 事件（durable，落盘 + 投影器按 tailStartSeq 定位回放起点）。
	 * </p>
	 * @param summary 完整 summary 文本
	 * @param compactionId 本次压缩产出的消息 ID
	 * @param tailStartSeq 近端消息段第一条消息的源事件 seq，null 表示 recent 为空
	 */
	void onEnded(String summary, CompactionId compactionId, Long tailStartSeq);

	/**
	 * 空实现（无 SSE 推送场景，如子 Agent 压缩、测试场景）。
	 */
	static CompactionCallbacks noop() {
		return new CompactionCallbacks() {
			@Override
			public void onStarted(CompactionId compactionId) {
			}

			@Override
			public void onEnded(String summary, CompactionId compactionId, Long tailStartSeq) {
			}
		};
	}

}
