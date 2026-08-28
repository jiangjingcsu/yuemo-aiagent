package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：上下文压缩警告（live-only，不持久化）。
 * <p>
 * 累计 token 超过警告阈值（默认 70%）时推送，提示前端上下文即将满。 不持久化到 jsonl，前端重连时通过下一次 doBeforeStream 推送恢复。
 * </p>
 *
 * @param accumulatedTokens 当前累计 token 数
 * @param warningThreshold 警告阈值（token 数）
 */
@SessionEventType(value = SessionEventTypes.COMPACT_WARNING, durable = false)
public record CompactionWarning(SessionId sessionId, long accumulatedTokens, long warningThreshold,
		Instant timestamp) implements SessionEvent {

	public CompactionWarning {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireMin(accumulatedTokens, 0, "accumulatedTokens");
		EventValidations.requireGreaterThan(warningThreshold, 0, "warningThreshold");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
