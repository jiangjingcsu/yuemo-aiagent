package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：记忆召回可见性指示（live-only，不持久化）。
 * <p>
 * type: session.next.memory.recalled, durable: false（live-only）
 * </p>
 * <p>
 * 每轮 turn 启动执行记忆两级召回后推送一次，携带本次注入/召回的记忆条数。 前端据此在上下文中展示「已召回 N 条记忆」的 轻量提示，让用户感知记忆系统是否在生效（对齐
 * hermes 的确定性召回指示 {@code describe_recall}，不依赖模型是否主动提及记忆）。
 * </p>
 * <p>
 * live-only 设计理由：召回条数是「瞬时状态」，无需持久化到事件流； 前端重连后由下一次 turn 的召回推送自动恢复，不需要历史回放。 仅当
 * {@code recalledCount > 0} 时才推送，避免「召回 0 条」这类无意义信号刷屏。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param recalledCount 本次注入的记忆条数（轻量索引 + 向量补充合计数）
 * @param timestamp 事件时间
 */
@SessionEventType(value = SessionEventTypes.MEMORY_RECALLED, durable = false)
public record MemoryRecalled(SessionId sessionId, int recalledCount, Instant timestamp) implements SessionEvent {

	public MemoryRecalled {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(timestamp, "timestamp");
		if (recalledCount < 0) {
			throw new IllegalArgumentException("recalledCount 不能为负数");
		}
	}

}