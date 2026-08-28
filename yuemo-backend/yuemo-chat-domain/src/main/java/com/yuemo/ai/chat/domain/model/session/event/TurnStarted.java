package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * 事件：Turn 开始（一次 AI 回复的起点）。
 * <p>
 * type: session.next.turn.started, durable: true
 * </p>
 * <p>
 * turnId 独立生成（turn_ 前缀），与 userMessageId 解耦。 一个 turn 内可能含多个 step（多轮工具调用）， 所有 step
 * 的内容（文本/推理/工具）聚合到同一条 AssistantMessage。
 * </p>
 * <p>
 * 推送时机：{@code ChatStreamOrchestrator.doStart} 开头（agent/model 解析后、gateway 调用前）。 Session
 * 聚合据此 创建 Turn 实体；StepStarted 据此把 stepId 路由到对应 Turn。
 * </p>
 * <p>
 * {@code parentInfo} 携带 subagent 父侧关系信息： main agent 场景为 null（不序列化），subagent 场景非 null
 * （序列化到前端 + 落盘 jsonl）。 前端收到 TurnStarted 时建立 childSessionId -&gt; parentInfo 映射，后续事件 靠
 * data.sessionId() 查映射路由。
 * </p>
 *
 * @param turnId 该 turn 的唯一标识（独立生成，turn_ 前缀）
 * @param userMessageId 触发该 turn 的用户消息 ID（"msg_" 前缀）
 * @param assistantMessageId 该 turn 产出的 AssistantMessage 的消息 ID（"amsg_" 前缀，独立生成）
 * @param agent 当前 Agent 标识，可 null
 * @param model 使用的模型选择器，可 null
 * @param parentInfo subagent 父侧关系信息，main agent 为 null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@SessionEventType(SessionEventTypes.TURN_STARTED)
public record TurnStarted(SessionId sessionId, TurnId turnId, PromptMessageId userMessageId,
		AssistantMessageId assistantMessageId, String agent, ModelSelector model, Instant timestamp,
		ParentInfo parentInfo) implements SessionEvent {

	public TurnStarted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(userMessageId, "userMessageId");
		EventValidations.requireNonNull(assistantMessageId, "assistantMessageId");
		// agent/model/parentInfo 按 Javadoc 允许 null
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
