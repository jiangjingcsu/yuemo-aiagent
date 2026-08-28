package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.List;

/**
 * 工作流运行快照（前端展示 / 编排层查询用，对齐 Claude Code 的 RunProgress）。
 * <p>
 * 不可变 record，变更经 withXxx 派生新实例（归约器线程安全）。
 * </p>
 *
 * @param runId 运行 ID
 * @param workflowName 工作流名称（meta.name 或 fallback）
 * @param status 运行状态
 * @param phases 已进入的 phase 列表
 * @param currentPhase 当前 phase（null = 无）
 * @param agents 子代理进度列表
 * @param returnValue 脚本顶层 return 值（completed 时）
 * @param error 失败原因（failed 时）
 * @param startedAt 启动时间戳
 * @param updatedAt 最近更新时间戳
 */
public record WorkflowRunSnapshot(String runId, String workflowName, WorkflowRunStatus status, List<String> phases,
		String currentPhase, List<AgentSnapshot> agents, Object returnValue, String error, long startedAt,
		long updatedAt) {

	/** 单个子代理进度。 */
	public record AgentSnapshot(int id, String label, String phase, String status, String resultKind,
			String outputShape, int tokenCount, int toolCount) {

		public AgentSnapshot withTokenCount(int n) {
			return new AgentSnapshot(id, label, phase, status, resultKind, outputShape, n, toolCount);
		}

		public AgentSnapshot withToolCount(int n) {
			return new AgentSnapshot(id, label, phase, status, resultKind, outputShape, tokenCount, n);
		}

		public AgentSnapshot withOutputShape(String s) {
			return new AgentSnapshot(id, label, phase, status, resultKind, s, tokenCount, toolCount);
		}
	}

	public WorkflowRunSnapshot withWorkflowName(String name) {
		return new WorkflowRunSnapshot(runId, name, status, phases, currentPhase, agents, returnValue, error, startedAt,
				System.currentTimeMillis());
	}

	public WorkflowRunSnapshot addPhase(String phase) {
		List<String> next = new java.util.ArrayList<>(phases);
		if (!next.contains(phase)) {
			next.add(phase);
		}
		return new WorkflowRunSnapshot(runId, workflowName, status, List.copyOf(next), phase, agents, returnValue,
				error, startedAt, System.currentTimeMillis());
	}

	public WorkflowRunSnapshot withCurrentPhase(String phase) {
		return new WorkflowRunSnapshot(runId, workflowName, status, phases, phase, agents, returnValue, error,
				startedAt, System.currentTimeMillis());
	}

	public WorkflowRunSnapshot upsertAgent(AgentSnapshot agent) {
		List<AgentSnapshot> next = new java.util.ArrayList<>(agents);
		int idx = indexOf(next, agent.id());
		if (idx >= 0) {
			next.set(idx, agent);
		}
		else {
			next.add(agent);
		}
		return new WorkflowRunSnapshot(runId, workflowName, status, phases, currentPhase, List.copyOf(next),
				returnValue, error, startedAt, System.currentTimeMillis());
	}

	public WorkflowRunSnapshot withStatus(WorkflowRunStatus s) {
		return new WorkflowRunSnapshot(runId, workflowName, s, phases, currentPhase, agents, returnValue, error,
				startedAt, System.currentTimeMillis());
	}

	public WorkflowRunSnapshot withReturnValue(Object v) {
		return new WorkflowRunSnapshot(runId, workflowName, status, phases, currentPhase, agents, v, error, startedAt,
				System.currentTimeMillis());
	}

	public WorkflowRunSnapshot withError(String e) {
		return new WorkflowRunSnapshot(runId, workflowName, status, phases, currentPhase, agents, returnValue, e,
				startedAt, System.currentTimeMillis());
	}

	public AgentSnapshot agent(int id) {
		for (AgentSnapshot a : agents) {
			if (a.id() == id) {
				return a;
			}
		}
		return new AgentSnapshot(id, null, null, "running", null, null, 0, 0);
	}

	private static int indexOf(List<AgentSnapshot> list, int id) {
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).id() == id) {
				return i;
			}
		}
		return -1;
	}

}