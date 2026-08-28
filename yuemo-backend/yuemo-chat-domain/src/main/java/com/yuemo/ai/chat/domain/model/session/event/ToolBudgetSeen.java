package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：Layer 0 工具结果定稿冻结（seenIds）。
 * <p>
 * type: session.next.tool.budget.seen, durable: true
 * </p>
 * <p>
 * Layer 0 预算检查时，本次扫描的所有 fresh 工具结果无论是否被裁剪都标记 budgetSeenAt（定稿冻结，对齐 Claude Code
 * ContentReplacementState.seenIds）。把 callId 集合落盘为 durable 事件，保证重启后回放事件流能恢复 budgetSeenAt
 * 状态——已定稿的结果不再进入预算裁剪，避免已发送过的结果被二次改写破坏前缀缓存。
 * </p>
 *
 * @param turnId 裁剪发生所属的 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=独立生成的 turnId）
 * @param callIds 本次定稿的 fresh callId 集合（tool 消息的 messageId 即为 callId）
 */
@SessionEventType(SessionEventTypes.TOOL_BUDGET_SEEN)
public record ToolBudgetSeen(SessionId sessionId, TurnId turnId, Set<String> callIds,
		Instant timestamp) implements SessionEvent {

	public ToolBudgetSeen {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNullSet(callIds, "callIds");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
