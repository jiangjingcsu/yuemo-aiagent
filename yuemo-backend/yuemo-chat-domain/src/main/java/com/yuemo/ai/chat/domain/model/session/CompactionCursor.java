package com.yuemo.ai.chat.domain.model.session;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;

/**
 * 压缩位点值对象 —— 记录最后一次 CompactionEnded 事件在事件流中的位置。
 * <p>
 * 持久化到会话元信息，供 ChatContext 初始化时 LLM 视图按需加载： 从 cursor.seq 位点开始读取事件流， 避免全量扫描历史事件 定位压缩点（P5
 * 修复）。
 * </p>
 * <p>
 * 语义：
 * </p>
 * <ul>
 * <li>{@code compactionId} -- CompactionEnded.compactionId（压缩消息自身的 ID）</li>
 * <li>{@code seq} —— CompactionEnded 事件在事件流中的 durable seq</li>
 * <li>{@code timestamp} —— CompactionEnded 事件的时间戳</li>
 * </ul>
 * <p>
 * {@link #NONE} 表示无历史压缩（cursor 未初始化或会话从未压缩过），Initializer 据此走全量回放路径。
 * </p>
 *
 * @param compactionId 压缩消息 ID，NONE 时为 null
 * @param seq 压缩事件的 durable seq，NONE 时为 0
 * @param timestamp 压缩事件时间戳，NONE 时为 null
 */
public record CompactionCursor(CompactionId compactionId, long seq, Instant timestamp) {

	/** 无历史压缩的空位点（初始状态） */
	public static final CompactionCursor NONE = new CompactionCursor(null, 0L, null);

	/** 是否为空位点（无历史压缩） */
	public boolean isPresent() {
		return compactionId != null && seq > 0;
	}

}
