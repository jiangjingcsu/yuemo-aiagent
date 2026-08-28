package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 工作流子代理进度事件（live-only，仅 SSE 推送）。
 * <p>
 * 引擎在 agent started/done/progress 时发布，前端据此展示运行中的子代理列表与实时 token/tool 计数。
 * </p>
 *
 * @param sessionId 会话 ID
 * @param runId 工作流运行 ID
 * @param agentId 引擎分配的 agent 序号（started/done/progress 关联键）
 * @param label 子代理标签（可为 null）
 * @param phase 所属阶段（可为 null）
 * @param status 状态（running / done）
 * @param resultKind 结果类型（done 时：ok / skipped / dead）
 * @param tokenCount 累计 token 数
 * @param toolCount 累计工具调用数
 * @param timestamp 事件时间
 */
@SessionEventType(value = SessionEventTypes.WORKFLOW_AGENT_PROGRESS, durable = false)
public record WorkflowAgentProgress(SessionId sessionId, String runId, int agentId, String label, String phase,
		String status, String resultKind, int tokenCount, int toolCount, Instant timestamp) implements SessionEvent {

	public WorkflowAgentProgress {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(runId, "runId");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

}