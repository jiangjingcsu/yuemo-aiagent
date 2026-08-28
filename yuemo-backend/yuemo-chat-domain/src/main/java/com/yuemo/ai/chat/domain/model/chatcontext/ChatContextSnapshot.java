package com.yuemo.ai.chat.domain.model.chatcontext;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;

/**
 * ChatContext 快照值对象（不可变）。
 * <p>
 * 用于 {@code ContextUpdated} SSE 事件和前端查询，携带 ChatContext 的核心统计字段。 每次
 * {@link ChatContext#snapshot()} 调用时产出一份不可变快照，供 advisor 推送 SSE 事件。
 * </p>
 *
 * <p>
 * 字段语义：
 * </p>
 * <ul>
 * <li>{@code estimatedTokens}：当前 messages 估算的累计 token 数（含 system 段）</li>
 * <li>{@code tokenThreshold}：压缩阈值（超过此值触发压缩）</li>
 * <li>{@code maxContextTokens}：最大上下文长度（模型 inputMaxTokens，供前端进度条全长）</li>
 * <li>{@code reservedOutputTokens}：预留最大输出 token（供前端进度条预留段）</li>
 * <li>{@code messageCount}：当前 messages 条数</li>
 * <li>{@code lastCompactionMessageId}：最近一次压缩产出的消息 ID（CompactionId），null 表示从未压缩</li>
 * <li>{@code lastCompactionAt}：最近一次压缩的时间戳 epoch millis，null 表示从未压缩</li>
 * </ul>
 *
 * @param estimatedTokens 当前估算 token 数
 * @param tokenThreshold 压缩阈值
 * @param maxContextTokens 最大上下文长度
 * @param reservedOutputTokens 预留最大输出 token
 * @param messageCount 消息条数
 * @param lastCompactionMessageId 最近一次压缩的消息 ID（CompactionId），可为 null
 * @param lastCompactionAt 最近一次压缩的时间戳 epoch millis，可为 null
 */
public record ChatContextSnapshot(long estimatedTokens, long tokenThreshold, long maxContextTokens,
		long reservedOutputTokens, int messageCount, CompactionId lastCompactionMessageId, Long lastCompactionAt) {

	/** 压缩进度百分比（0-100，estimatedTokens / tokenThreshold） */
	public int percent() {
		if (tokenThreshold <= 0) {
			return 0;
		}
		return (int) Math.min(100, Math.round((double) estimatedTokens / tokenThreshold * 100));
	}

}
