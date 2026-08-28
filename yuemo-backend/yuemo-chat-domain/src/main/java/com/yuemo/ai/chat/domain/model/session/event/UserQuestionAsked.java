package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：向用户发起问题询问（AskUserQuestion 工具触发）。
 *
 * <p>
 * type: {@link SessionEventTypes#USER_QUESTION_ASKED}, durable: false（live-only，仅 SSE
 * 推送，不持久化到事件流）。
 * </p>
 *
 * <p>
 * 当 AskUserQuestionTool 调用
 * {@link com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort#ask}
 * 时，YuemoUserQuestionCoordinator 发布此事件。前端 SSE 订阅端收到事件后展示多问题选择对话框， 用户回复后调用 {@code POST
 * /api/session/{id}/questions/{askId}/resolve} 端点提交答案。
 * </p>
 *
 * <p>
 * <b>questionsJson 原样转发</b>：本事件不解析 questions JSON，直接以字符串形式转发给前端。 前端按 AskUserQuestion
 * inputschema.json 自己解析渲染。优点：domain 层零 Jackson 依赖，Coordinator 无需 ObjectMapper。
 * </p>
 *
 * @param sessionId 父 session id（事件推送目标 session；subagent 场景=父sid，main agent 场景=当前sid）
 * @param childSessionId 子 session id（subagent 场景=子sid，main agent 场景=null）
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param askId 询问唯一 id（前端用它关联 resolve 请求）
 * @param questionsJson 问题列表 JSON 原文（AskUserQuestion 工具的 questions 参数）
 * @param timestamp 创建时间
 */
@SessionEventType(value = SessionEventTypes.USER_QUESTION_ASKED, durable = false)
public record UserQuestionAsked(SessionId sessionId, SessionId childSessionId, TurnId turnId, StepId stepId,
		AskId askId, String questionsJson, Instant timestamp) implements SessionEvent {

	public UserQuestionAsked {
		EventValidations.requireNonNull(sessionId, "sessionId");
		// childSessionId 按 Javadoc 允许 null（main agent 场景）
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(askId, "askId");
		EventValidations.requireNonBlank(questionsJson, "questionsJson");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
