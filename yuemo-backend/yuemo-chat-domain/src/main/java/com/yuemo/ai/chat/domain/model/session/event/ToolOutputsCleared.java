package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：工具输出清理（Layer 1 Microcompact）。
 * <p>
 * type: session.next.tool.outputs.cleared, durable: true
 * </p>
 * <p>
 * 当 Microcompact 规则裁剪命中文档时，把被清理的 {@code callId} 集合落盘为 durable 事件， 保证重启后回放事件流能恢复
 * {@code clearedAt} 状态（对齐 Layer 0 {@link ToolResultsBudgeted} 的持久化思路）。 清理只改变内存中
 * ChatContextMessage 的 clearedAt 字段（转换为占位符文本），不涉及外部文件。
 * </p>
 *
 * @param turnId 裁剪发生所属的 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=独立生成的 turnId）
 * @param callIds 被清理的 callId 集合（tool 消息的 messageId 即为 callId）
 */
@SessionEventType(SessionEventTypes.TOOL_OUTPUTS_CLEARED)
public record ToolOutputsCleared(SessionId sessionId, TurnId turnId, Set<String> callIds,
		Instant timestamp) implements SessionEvent {

	public ToolOutputsCleared {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNullSet(callIds, "callIds");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}