package com.yuemo.ai.chat.domain.model.capability.tool.workflow;


/**
 * 工作流进度事件（引擎 → 宿主的领域事件，所有子类型携带 runId 便于并发路由）。
 * <p>
 * 对齐 Claude Code 的 {@code ProgressEvent}。由 infra 引擎 emit，application 层 负责把事件转换为
 * SessionEvent（SSE 推送）与运行状态快照。live 语义，不落盘。
 * </p>
 */
public sealed interface WorkflowProgressEvent
		permits WorkflowProgressEvent.RunStarted, WorkflowProgressEvent.PhaseStarted, WorkflowProgressEvent.PhaseDone,
		WorkflowProgressEvent.AgentStarted, WorkflowProgressEvent.AgentDone, WorkflowProgressEvent.AgentProgress,
		WorkflowProgressEvent.Log, WorkflowProgressEvent.RunDone {

	/** 运行 ID（所有事件携带，路由到对应运行） */
	String runId();

	/** 启动事件：携带工作流名与 meta（供展示） */
	record RunStarted(String runId, String workflowName, WorkflowMeta meta) implements WorkflowProgressEvent {

	}

	/** 阶段开始 */
	record PhaseStarted(String runId, String phase) implements WorkflowProgressEvent {

	}

	/** 阶段结束 */
	record PhaseDone(String runId, String phase) implements WorkflowProgressEvent {

	}

	/** 子代理开始（agentId 为引擎分配的唯一序号，精确关联 started/done） */
	record AgentStarted(String runId, int agentId, String label, String phase) implements WorkflowProgressEvent {

	}

	/** 子代理结束（携带结果，供面板展示 outputShape/model/token 等） */
	record AgentDone(String runId, int agentId, String label, String phase,
			AgentRunResult result) implements WorkflowProgressEvent {

	}

	/** 子代理运行中的增量进度（token/tool 计数，高频率） */
	record AgentProgress(String runId, int agentId, String label, String phase, int tokenCount,
			int toolCount) implements WorkflowProgressEvent {

	}

	/** 脚本 log() 消息 */
	record Log(String runId, String message) implements WorkflowProgressEvent {

	}

	/** 运行终结（completed / failed / killed） */
	record RunDone(String runId, WorkflowRunStatus status, Object returnValue,
			String error) implements WorkflowProgressEvent {

	}

}