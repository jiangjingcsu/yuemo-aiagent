package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：工具结果预算裁剪（Layer 0 ToolResultBudget）。
 * <p>
 * type: session.next.tool.results.budgeted, durable: true
 * </p>
 * <p>
 * 当 per-turn 聚合预算裁剪命中文档时，把 {@code callId → preview} 映射落盘为 durable 事件， 保证重启后回放事件流能恢复
 * preview 状态（对齐 Claude Code 的 ContentReplacementRecord 思路）。 完整结果已由 ToolResultBudget 落盘到
 * ToolOutputStore 目录，preview 文本自包含在本事件中， 回放时无需重新落盘。
 * </p>
 *
 * @param turnId 裁剪发生所属的 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=独立生成的 turnId）
 * @param callIdToPreview callId → preview 文本映射（tool 消息的 messageId 即为 callId）
 */
@SessionEventType(SessionEventTypes.TOOL_RESULTS_BUDGETED)
public record ToolResultsBudgeted(SessionId sessionId, TurnId turnId, Map<String, String> callIdToPreview,
		Instant timestamp) implements SessionEvent {

	public ToolResultsBudgeted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNullMap(callIdToPreview, "callIdToPreview");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}