package com.yuemo.ai.chat.domain.model.session;

import java.util.Objects;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * subagent 调用的父侧关系信息值对象（聚合根 + 事件层共用）。
 * <p>
 * 携带在 {@code TurnStarted} / {@code TurnEnded} / {@code TurnFailed} 事件中，让事件自包含父 session
 * 关系信息，前端收到 TurnStarted 时建立 childSessionId -&gt; parentInfo 映射， 收到 TurnEnded/TurnFailed
 * 时删除映射。其余事件前端通过 data.sessionId() 查映射表即可路由，无需每事件重复携带。
 * </p>
 * <p>
 * 同时由 {@code Session} 聚合根持有（main agent 场景为 null，subagent 场景非 null），供
 * {@code OrchestratorStreamCallbacks} 查询 rootTurnId / parentSessionId 等信息——Spring AI
 * gateway 与 ToolContext 不再透传领域 ID，callback 从 session.parentInfo() 自查。
 * </p>
 * <p>
 * main agent 场景下整个 parentInfo 为 null（事件 record 字段为 null）， 不序列化到前端；subagent 场景下非
 * null，随事件落盘到 jsonl，重启后 HTTP 快照能正常读回。
 * </p>
 *
 * @param parentSessionId 父 session ID
 * @param parentTurnId 父 session 的 turnId（subagent 调用发生的 turn）
 * @param parentStepId 父 session 的 stepId（subagent 调用发生的 step）
 * @param rootTurnId 根 turn ID（最顶层 main session 的 turnId，用于文件快照级联回滚；main session 自己时由
 * callback 返回 session.currentTurnId()，subagent 时从父 ParentInfo 透传）
 * @param agentName 子 agent 名称（前端展示用）
 * @param depth 嵌套深度
 * @param task 子 agent 任务描述
 */
public record ParentInfo(SessionId parentSessionId, TurnId parentTurnId, StepId parentStepId, TurnId rootTurnId,
		String agentName, int depth, String task) {

	public ParentInfo {
		Objects.requireNonNull(parentSessionId, "parentSessionId 不能为空");
		Objects.requireNonNull(parentTurnId, "parentTurnId 不能为空");
		Objects.requireNonNull(parentStepId, "parentStepId 不能为空");
		Objects.requireNonNull(rootTurnId, "rootTurnId 不能为空");
		if (agentName == null || agentName.isBlank()) {
			throw new IllegalArgumentException("agentName 不能为空白");
		}
		if (depth < 0) {
			throw new IllegalArgumentException("depth 不能小于 0，实际值: " + depth);
		}
		if (task == null || task.isBlank()) {
			throw new IllegalArgumentException("task 不能为空白");
		}
	}
}
