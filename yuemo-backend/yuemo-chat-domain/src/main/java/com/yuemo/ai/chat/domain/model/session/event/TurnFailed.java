package com.yuemo.ai.chat.domain.model.session.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import java.time.Instant;

/**
 * 事件：Turn 失败结束（一次 AI 回复以错误定稿）。
 * <p>
 * type: session.next.turn.failed, durable: true
 * </p>
 * <p>
 * turn=message 模型：TurnFailed 是 turn 的显式失败结束信号，投影器据此把 turn builder finalize 为错误态
 * AssistantMessage（finish=ERROR）。与 {@link TurnEnded} 互斥。
 * </p>
 * <p>
 * 推送时机： (1) {@code ChatStreamOrchestrator.doStart} 的 doOnComplete 回调（chatStream 流完成，但
 * turn 内有 StepFailed 时）； (2) doOnError 兜底（advisor 未及推 StepFailed 的边缘路径）； (3) catch
 * 块（启动阶段异常， turn 直接失败）。
 * </p>
 * <p>
 * {@code parentInfo} 携带 subagent 父侧关系信息： main agent 场景为 null（不序列化），subagent 场景非 null
 * （序列化到前端 + 落盘 jsonl）。 前端收到 TurnFailed 时删除 childSessionId -&gt; parentInfo 映射。
 * </p>
 *
 * @param turnId 该 turn 的唯一标识
 * @param error 失败错误信息
 * @param parentInfo subagent 父侧关系信息，main agent 为 null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@SessionEventType(SessionEventTypes.TURN_FAILED)
public record TurnFailed(SessionId sessionId, TurnId turnId, ErrorInfo error, Instant timestamp,
		ParentInfo parentInfo) implements SessionEvent {

	public TurnFailed {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(error, "error");
		EventValidations.requireNonNull(timestamp, "timestamp");
		// parentInfo 按 Javadoc 允许 null（main agent 场景）
	}
}
