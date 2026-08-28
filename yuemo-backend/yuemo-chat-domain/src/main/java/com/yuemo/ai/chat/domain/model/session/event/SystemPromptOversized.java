package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：系统提示词过大告警（live-only，不持久化）。
 * <p>
 * system 段 token 达到或超过自动压缩阈值时推送。压缩无法裁掉 system 段（system 由 {@code SystemPromptStore}
 * 独立管理，不参与对话历史压缩），若照常触发压缩会演变成每次 doBeforeStream 都重复压缩、却始终无法收敛的死循环。故此时跳过压缩并推送本告警，提示前端
 * 用户需切换模型 / 精简系统提示词配置。
 * </p>
 *
 * @param systemTokens system 段累计 token 数
 * @param autoCompactThreshold 当前自动压缩阈值（token 数）
 */
@SessionEventType(value = SessionEventTypes.SYSTEM_PROMPT_OVERSIZED, durable = false)
public record SystemPromptOversized(SessionId sessionId, long systemTokens, long autoCompactThreshold,
		Instant timestamp) implements SessionEvent {

	public SystemPromptOversized {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireMin(systemTokens, 0, "systemTokens");
		EventValidations.requireGreaterThan(autoCompactThreshold, 0, "autoCompactThreshold");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}