package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：工具调用发起（输入已组装完成）。
 * <p>
 * type: session.next.tool.started, durable: true
 * </p>
 *
 * <p>
 * 工具事件统一模型的「开始」事件，替代原 {@code ToolCalled}。 与 {@link ToolSuccess}/{@link ToolFailed} 配对，由
 * {@code DomainToolCallbackAdapter.call} 在调用 {@code ToolEventListener.onToolStart} 时经
 * {@code StreamCallbacks.onToolStart} 回调 application 层，由 Session 聚合根命令方法产出。
 * </p>
 *
 * @param turnId 所属 turn 的标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param callId 工具调用 ID（与 LLM tool_call.id 一致）
 * @param tool 工具名称
 * @param input 工具输入参数（解析后的 Map 形式）
 * @param provider 提供商标识，可 null
 */
@SessionEventType(SessionEventTypes.TOOL_STARTED)
public record ToolStarted(SessionId sessionId, TurnId turnId, StepId stepId, ToolCallId callId, String tool,
		Map<String, Object> input, String provider, Instant timestamp) implements SessionEvent {

	public ToolStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(callId, "callId");
		EventValidations.requireNonBlank(tool, "tool");
		// input 兜底空 Map：兼容 LLM 偶发空入参 + 外部 new，再做不可变拷贝
		input = EventValidations.nullableMapToEmpty(input);
		// provider 按 Javadoc 允许 null
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
