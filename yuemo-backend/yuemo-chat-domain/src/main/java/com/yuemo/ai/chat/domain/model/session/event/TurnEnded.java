package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.TurnEndReason;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：Turn 正常结束（一次 AI 回复完成）。
 * <p>
 * type: session.next.turn.ended, durable: true
 * </p>
 * <p>
 * turn=message 模型：TurnEnded 是 turn 的显式结束信号，投影器据此把累积的 turn builder finalize 为一条
 * AssistantMessage（id=turnId）。turn 内各 step 的 cost/tokens 已在 StepEnded 时累积， 本事件不重复携带。
 * </p>
 * <p>
 * 推送时机：{@code ChatStreamOrchestrator.doStart} 的 doOnComplete 回调（chatStream 流正常完成，且 turn
 * 内无 StepFailed 时）。与 {@link TurnFailed} 互斥。
 * </p>
 * <p>
 * <b>终结原因</b>：{@code endReason} 区分可控终结的具体场景（{@link TurnEndReason#NORMAL} 正常完成 /
 * {@link TurnEndReason#STEP_LIMIT_REACHED} 达到 step 上限 /
 * {@link TurnEndReason#OUTPUT_TRUNCATED} 输出被截断 / {@link TurnEndReason#USER_CANCELLED}
 * 用户取消）。 异常终结一律走 {@link TurnFailed}，不混用本事件。 {@code reasonDetail} 提供人类可读的补充说明（可空）。
 * </p>
 * <p>
 * {@code parentInfo} 携带 subagent 父侧关系信息： main agent 场景为 null（不序列化），subagent 场景非 null
 * （序列化到前端 + 落盘 jsonl）。 前端收到 TurnEnded 时删除 childSessionId -&gt; parentInfo 映射。
 * </p>
 * <p>
 * <b>兼容性</b>：旧 jsonl 数据可能无 {@code endReason}/{@code reasonDetail} 字段，Jackson 反序列化时传 null。
 * 紧凑构造器对 {@code endReason == null} 兜底为 {@link TurnEndReason#NORMAL}，保证旧数据可重放。
 * </p>
 *
 * @param turnId 该 turn 的唯一标识
 * @param endReason 终结原因（旧数据缺失时兜底为 {@link TurnEndReason#NORMAL}）
 * @param reasonDetail 补充说明，可空（如"达到最大步数 3"、"LLM 输出截断"等）
 * @param parentInfo subagent 父侧关系信息，main agent 为 null
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@SessionEventType(SessionEventTypes.TURN_ENDED)
public record TurnEnded(SessionId sessionId, TurnId turnId, TurnEndReason endReason, String reasonDetail,
		Instant timestamp, ParentInfo parentInfo) implements SessionEvent {

	/**
	 * 兼容旧调用方：{@code endReason} 默认 {@link TurnEndReason#NORMAL}，{@code reasonDetail} 默认
	 * {@code null}。
	 * <p>
	 * 旧调用方仍按 {@code (sessionId, turnId, timestamp, parentInfo)} 4 参数构造， 阶段 2 在
	 * Session/Turn 中迁移为显式传 {@code endReason} 后可移除本重载。
	 * </p>
	 */
	public TurnEnded(SessionId sessionId, TurnId turnId, Instant timestamp, ParentInfo parentInfo) {
		this(sessionId, turnId, TurnEndReason.NORMAL, null, timestamp, parentInfo);
	}

	public TurnEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		// 兼容旧数据：endReason 缺失时回退 NORMAL（旧 jsonl 事件无此字段，Jackson 反序列化传 null）
		if (endReason == null) {
			endReason = TurnEndReason.NORMAL;
		}
		// reasonDetail 按 Javadoc 允许 null
		EventValidations.requireNonNull(timestamp, "timestamp");
		// parentInfo 按 Javadoc 允许 null（main agent 场景）
	}
}
