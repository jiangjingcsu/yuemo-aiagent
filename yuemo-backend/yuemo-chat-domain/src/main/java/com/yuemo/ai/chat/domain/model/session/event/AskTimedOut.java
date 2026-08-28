package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：询问超时（AskUserQuestion / 权限询问共用）。
 *
 * <p>
 * type: {@link SessionEventTypes#ASK_TIMED_OUT}, durable: false（live-only，仅 SSE
 * 推送，不持久化到事件流）。
 * </p>
 *
 * <p>
 * 当
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionToolPolicy}
 * 触发的 UserQuestionAsk 或 {@code PermissionAskPort} 触发权限询问在 {@code ask.timeoutSeconds}
 * 内未收到用户回复时，对应 Coordinator（{@code YuemoUserQuestionCoordinator} /
 * {@code YuemoPermissionAskCoordinator}）发布本事件。前端 SSE 订阅端收到后按 {@code askId} 关闭对应的询问弹框（无需调
 * resolve 提交，askId 已被后端移除）。
 * </p>
 *
 * <p>
 * <b>单一事件承载两类询问</b>：askId 全局唯一，前端在用户问题队列与权限询问队列中 各自按 askId 匹配移除即可定位到具体弹框，故无需 kind 区分字段。
 * </p>
 *
 * @param sessionId 事件推送目标 session id（main agent=当前sid；subagent=父sid）
 * @param askId 超时的询问唯一 id（前端据此关闭对应弹框）
 * @param timestamp 创建时间
 */
@SessionEventType(value = SessionEventTypes.ASK_TIMED_OUT, durable = false)
public record AskTimedOut(SessionId sessionId, AskId askId, Instant timestamp) implements SessionEvent {

	public AskTimedOut {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(askId, "askId");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}