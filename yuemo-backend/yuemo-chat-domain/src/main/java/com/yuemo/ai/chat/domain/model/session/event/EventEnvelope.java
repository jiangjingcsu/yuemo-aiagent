package com.yuemo.ai.chat.domain.model.session.event;

import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 事件信封 -- 所有 SSE 推送和事件流持久化的统一格式。
 * <p>
 * seq 字段非 null = 持久化到事件流，可重放； seq 字段为 null = live-only，仅 SSE 推送，不持久化。
 * </p>
 * <p>
 * 全局 SSE 架构（1 条全局连接）：
 * </p>
 * <ul>
 * <li>workspaceId 字段：事件所属工作区，由 EventBus 在推送全局 SSE 前填充（EventStore.append 返回的 envelope 该字段为
 * null，因为持久化层不关心路由信息）。前端按 (workspaceId, sessionId) 路由到对应 store。</li>
 * <li>seq 字段：仅 durable 事件有，前端用于和 HTTP 历史快照对齐去重，不用于续传</li>
 * <li>data 类型从 Object 改为 SessionEvent，类型安全，支持 sealed 模式匹配</li>
 * <li>subagent 父子关系由 TurnStarted/TurnEnded/TurnFailed 事件的 ParentInfo 自携带， 前端据此建立
 * childSessionId -> parentSessionId 映射，其余事件靠 data.sessionId() 查映射路由</li>
 * </ul>
 *
 * @param id 事件 ID，"evt_" + ascending
 * @param type 事件类型字符串，如 "session.next.text.delta"（信封层，data 不再携带 type）
 * @param data 事件本身（SessionEvent 实现类，纯业务对象）
 * @param seq 事件版本号（会话内单调递增），由 EventStore 在 append 时分配；null 表示 live-only 事件
 * @param workspaceId 工作区 ID，仅 SSE 推送时由 EventBus 填充（持久化层构造时为 null）
 */
public record EventEnvelope(EventId id, String type, SessionEvent data, Long seq, WorkspaceId workspaceId) {

	public EventEnvelope {
		EventValidations.requireNonNull(id, "id");
		EventValidations.requireNonBlank(type, "type");
		EventValidations.requireNonNull(data, "data");
		// seq 按 Javadoc 允许 null（live-only 事件无 seq）
		// workspaceId 按 Javadoc 允许 null（持久化层构造时为 null）
	}

	/**
	 * 返回带 workspaceId 的新 envelope（不可变 copy）。
	 * <p>
	 * 供 EventBus 在推送全局 SSE 前填充 workspaceId。EventStore.append 返回的 envelope 该字段为 null，
	 * EventBus 查 sessionWorkspaces 映射拿到 workspaceId 后调用本方法生成新 envelope 再推 sink。
	 * </p>
	 * @param wsId 工作区 ID
	 * @return 带 workspaceId 的新 envelope
	 */
	public EventEnvelope withWorkspace(WorkspaceId wsId) {
		return new EventEnvelope(id, type, data, seq, wsId);
	}
}
