package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowJournalPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowProgressEmitter;

/**
 * 一次工作流运行的执行请求（引擎输入聚合）。
 * <p>
 * 引擎只依赖本聚合的领域端口（journal/agent/progress），不感知宿主实现。
 * </p>
 *
 * @param scriptBody 已剥离 meta 的脚本函数体（由 WorkflowScriptParser 产出）
 * @param args 暴露给脚本的全局参数（任意 JSON 兼容值）
 * @param runId 运行 ID
 * @param workflowName 工作流名称（进度事件与 journal 关联用）
 * @param maxConcurrency 并发槽数（null = 默认 3）
 * @param maxTotalAgents agent() 调用总数上限（null = 默认 1000）
 * @param maxItemsPerCall parallel/pipeline 单次条目上限（null = 默认 4096）
 * @param budgetTotal 输出 token 预算上限（null = 不限制）
 * @param resume 是否从 journal 回放（true 时先读 journal，命中直接返回缓存结果）
 * @param journalPort journal 持久化（可 null = 不落盘）
 * @param agentPort 子代理后端（agent() hook）
 * @param progressEmitter 进度事件出口
 * @param cancellation 取消令牌（isDone 表示已取消；null = 不可取消）
 */
public record WorkflowExecutionRequest(String scriptBody, Object args, String runId, String workflowName,
		Integer maxConcurrency, Integer maxTotalAgents, Integer maxItemsPerCall, Long budgetTotal, boolean resume,
		WorkflowJournalPort journalPort, WorkflowAgentPort agentPort, WorkflowProgressEmitter progressEmitter,
		CompletableFuture<Void> cancellation) {

	/** 是否已请求取消（cancellation 非空且已完成）。 */
	public boolean isCancelled() {
		return cancellation != null && cancellation.isDone();
	}

}