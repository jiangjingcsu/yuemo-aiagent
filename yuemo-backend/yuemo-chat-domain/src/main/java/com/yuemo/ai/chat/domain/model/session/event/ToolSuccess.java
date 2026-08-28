package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：工具调用成功。
 * <p>
 * type: session.next.tool.success, durable: true
 * </p>
 *
 * <p>
 * 工具事件模型的「成功」分支，与 {@link ToolFailed} 互斥。 由 {@code StreamCallbacks.onToolSuccess}
 * 在工具执行成功结束时回调 application 层，由 Session 聚合根命令方法产出。
 * </p>
 *
 * <p>
 * <b>拆分理由</b>：工具成功与失败的消息结构差别大——成功携带 {@link ToolResult}（含 structured + content +
 * outputPaths），失败携带 {@link com.yuemo.ai.chat.domain.model.shared.ErrorInfo}。 合并到一个 record
 * 会导致字段冗余（每次必有一个为 null），故按结构差异拆分。
 * </p>
 *
 * @param turnId 所属 turn 的标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param callId 工具调用 ID（与 LLM tool_call.id 一致）
 * @param tool 工具名称
 * @param result 成功 payload（structured + content + outputPaths）
 * @param provider 提供商标识，可 null
 */
@SessionEventType(SessionEventTypes.TOOL_SUCCESS)
public record ToolSuccess(SessionId sessionId, TurnId turnId, StepId stepId, ToolCallId callId, String tool,
		ToolResult result, String provider, Instant timestamp) implements SessionEvent {

	public ToolSuccess {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(callId, "callId");
		EventValidations.requireNonBlank(tool, "tool");
		EventValidations.requireNonNull(result, "result");
		// provider 按 Javadoc 允许 null
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
