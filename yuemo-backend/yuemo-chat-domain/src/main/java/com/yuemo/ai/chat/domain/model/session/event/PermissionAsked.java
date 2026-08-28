package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：向用户发起权限询问（PlanEnter/ExitPlanMode 及 ParallelToolCallingManager 的 Ask 决策触发）。
 *
 * <p>
 * type: {@link SessionEventTypes#PERMISSION_ASKED}, durable: false（live-only，仅 SSE
 * 推送，不持久化到事件流）。
 * </p>
 *
 * <p>
 * 当工具调用 {@link com.yuemo.ai.chat.domain.port.permission.PermissionAskPort#ask}
 * 时，YuemoPermissionAskCoordinator 发布此事件。前端 SSE 订阅端收到事件后展示权限确认对话框， 用户回复后调用 {@code POST
 * /api/session/{id}/permission/{askId}/resolve} 端点提交决策。
 * </p>
 *
 * <p>
 * <b>inputJson 原样转发</b>：本事件不解析 inputJson，直接以字符串形式转发给前端。 前端按工具 schema 自己解析渲染。
 * </p>
 *
 * @param sessionId 父 session id（事件推送目标 session；subagent 场景=父sid，main agent 场景=当前sid）
 * @param childSessionId 子 session id（subagent 场景=子sid，main agent 场景=null）
 * @param turnId 所属 turn 的唯一标识（前端按 turnId 聚合到 AssistantMessage）
 * @param stepId 所属 step 的标识
 * @param askId 询问唯一 id（前端用它关联 resolve 请求）
 * @param callId 工具调用 id（前端关联工具调用上下文）
 * @param toolName 工具名称（如 "Bash"、"PlanEnter"）
 * @param inputJson 工具输入参数 JSON 原文（前端按 schema 渲染展示）
 * @param timestamp 创建时间
 */
@SessionEventType(value = SessionEventTypes.PERMISSION_ASKED, durable = false)
public record PermissionAsked(SessionId sessionId, SessionId childSessionId, TurnId turnId, StepId stepId, AskId askId,
		ToolCallId callId, String toolName, String inputJson, Instant timestamp) implements SessionEvent {

	public PermissionAsked {
		EventValidations.requireNonNull(sessionId, "sessionId");
		// childSessionId 按 Javadoc 允许 null（main agent 场景）
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(stepId, "stepId");
		EventValidations.requireNonNull(askId, "askId");
		EventValidations.requireNonNull(callId, "callId");
		EventValidations.requireNonBlank(toolName, "toolName");
		EventValidations.requireNonBlank(inputJson, "inputJson");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
