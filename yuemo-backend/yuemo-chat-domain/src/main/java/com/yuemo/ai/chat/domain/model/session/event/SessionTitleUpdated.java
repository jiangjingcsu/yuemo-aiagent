package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：会话标题更新（durable，落盘 + SSE 推送）。
 * <p>
 * type: session.next.title.updated, durable: true
 * </p>
 * <p>
 * 由 TitleGenerator 生成标题后产出，经 EventBus 发布（落盘 + SSE 推送）。 前端收到后更新会话列表/侧边栏的标题显示。
 * </p>
 * <p>
 * 与 {@code switchModel} 等"纯元数据更新不产出 SessionEvent"的方法不同—— 标题更新是用户可感知的 会话级变更（侧边栏/列表实时刷新），需要
 * SSE 推送给前端，故走事件流路径而非仅 session.json 落盘。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param title 新标题（保证非空非 blank，由 {@code Session.updateTitle} 校验）
 * @param timestamp 事件发生时间
 * @author yuemo
 */
@SessionEventType(SessionEventTypes.SESSION_TITLE_UPDATED)
public record SessionTitleUpdated(SessionId sessionId, String title, Instant timestamp) implements SessionEvent {

	public SessionTitleUpdated {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonBlank(title, "title");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
