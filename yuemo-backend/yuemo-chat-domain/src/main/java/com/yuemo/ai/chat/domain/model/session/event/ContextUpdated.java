package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.Set;

import com.yuemo.ai.chat.domain.enums.ChangedSection;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextSnapshot;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 事件：上下文统计更新（live-only，不持久化）。
 * <p>
 * type: session.next.context.updated, durable: false（live-only）
 * </p>
 * <p>
 * 每轮 {@code doBeforeStream} 从 {@code ChatContext} 重建 instructions 后推送， 携带最新的 token 数、阈值、
 * 消息条数、压缩状态。前端 {@code ContextPanel} 据此更新进度条和压缩状态显示。
 * </p>
 * <p>
 * <b>变化量（changedSections）</b>：当 ChatContext 发生结构变化（新增/更新消息、工具结果、系统提示词、工具白名单等）
 * 时，本事件携带变化的模块标记，前端据此调用 {@code GET /api/session/:id/context} 按模块拉取最新详情。 {@code null}
 * 表示仅统计值变化、无结构变更，前端无需刷新详情（原 {@code ContextChangedSignal} 职责并入本事件）。
 * </p>
 *
 * <p>
 * live-only 设计理由：上下文统计是"瞬时状态"，无需持久化到事件流； 前端重连时通过下一次 doBeforeStream 推送自动恢复最新状态，不需要历史回放。
 * </p>
 *
 * @param snapshot ChatContext 快照（含 token 数、阈值、消息条数、压缩状态）
 * @param changedSections 本次结构变化的模块标记集合，null 表示无结构变更（仅统计变化）
 */
@SessionEventType(value = SessionEventTypes.CONTEXT_UPDATED, durable = false)
public record ContextUpdated(SessionId sessionId, ChatContextSnapshot snapshot, Set<ChangedSection> changedSections,
		Instant timestamp) implements SessionEvent {

	public ContextUpdated {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(snapshot, "snapshot");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

	/**
	 * 便捷构造：无结构变更（仅统计值变化），changedSections 为 null。
	 * @param sessionId 会话 ID
	 * @param snapshot 上下文快照
	 * @param timestamp 事件时间
	 */
	public ContextUpdated(SessionId sessionId, ChatContextSnapshot snapshot, Instant timestamp) {
		this(sessionId, snapshot, null, timestamp);
	}
}
