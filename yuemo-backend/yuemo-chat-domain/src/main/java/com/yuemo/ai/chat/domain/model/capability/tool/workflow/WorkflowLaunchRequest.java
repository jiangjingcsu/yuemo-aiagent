package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.concurrent.CompletableFuture;

import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowJournalPort;

/**
 * 工作流启动请求（工具执行器构造，经 {@code WorkflowOrchestratorPort.launch} 提交编排层）。
 *
 * @param scriptBody 已剥离 meta 的脚本函数体
 * @param args 暴露给脚本的全局参数
 * @param runId 运行 ID（null = 编排层生成 wf_ 前缀 ID）
 * @param workflowName 工作流名称（进度展示用）
 * @param maxConcurrency 并发槽数（null = 默认 3）
 * @param resume 是否从 journal 回放
 * @param callbacks 当前会话回调（onInvokeSubagent 走这里）
 * @param workspace 当前工作区
 * @param journalPort journal 存储（null = 不落盘）
 * @param cancellation 取消令牌（null = 编排层新建）
 */
public record WorkflowLaunchRequest(String scriptBody, Object args, String runId, String workflowName,
		Integer maxConcurrency, boolean resume, StreamCallbacks callbacks, Workspace workspace,
		WorkflowJournalPort journalPort, CompletableFuture<Void> cancellation) {

}