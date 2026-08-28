package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：工具调用被 LLM 输出截断。
 * <p>
 * type: session.next.tool.truncated, durable: true
 * </p>
 * <p>
 * 当 LLM 因 {@code finish_reason=length}（max_tokens 截断）或 {@code pause_turn}（Anthropic 暂停）
 * 而未能发完 tool call 的 arguments 时， 由 {@code CompactingToolCallingAdvisor.doAfterStream}
 * 检测并发布本事件。 与 {@link ToolFailed} 的区别： {@link ToolFailed} 是工具执行失败（工具已调用，执行过程出错）；
 * 本事件是工具调用本身被 LLM 截断、<b>从未执行</b>（arguments 不完整，无法调用）。
 * </p>
 * <p>
 * <b>落盘但不进入 ChatContext</b>：本事件仅作为前端展示和审计用，<b>不</b>作为 assistant tool_call 追加到
 * ChatContext。原因是残缺的 tool call（arguments 空串或非合法 JSON）若进入 ChatContext， 下一轮 LLM 请求会因
 * arguments 非合法 JSON 被服务端拒绝（400 错误）。 截断后的处理由 {@code CompactingToolCallingAdvisor} 决定：
 * </p>
 * <ul>
 * <li>有完整 tool call → 过滤残缺的，执行完整的，循环继续</li>
 * <li>全部残缺 → 退出循环，前端显示"继续"按钮（turn 的 finish=length/pause_turn）</li>
 * </ul>
 *
 * @param turnId 所属 turn 的标识
 * @param stepId 所属 step 的标识
 * @param callId 被截断的 tool call ID（LLM 返回的 tool_call.id）
 * @param toolName 被截断的工具名
 * @param arguments 被截断的原始 arguments（通常是空串或不完整的 JSON 片段）
 * @param finishReason 触发截断的原始 finish_reason（length / pause_turn 等，provider 原始字符串）
 * @param reasonDesc 面向用户的中文描述（来自 {@code FinishReason.desc()}），前端直接展示，落盘到 jsonl
 */
@SessionEventType(SessionEventTypes.TOOL_TRUNCATED)
public record ToolTruncated(SessionId sessionId, TurnId turnId, StepId stepId, ToolCallId callId, String toolName,
		String arguments, String finishReason, String reasonDesc, Instant timestamp) implements SessionEvent {

	public ToolTruncated {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(callId, "callId");
		EventValidations.requireNonBlank(toolName, "toolName");
		// arguments 允许空串（LLM 截断时可能是空串），但不允许 null
		EventValidations.requireNonNull(arguments, "arguments");
		EventValidations.requireNonBlank(finishReason, "finishReason");
		EventValidations.requireNonBlank(reasonDesc, "reasonDesc");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
