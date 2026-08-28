package com.yuemo.ai.chat.application.workflow;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunIds;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunSnapshot;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowOrchestratorPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowScriptExecutorPort;

/**
 * 工作流编排器（application 层，对齐 Claude Code 的 service.ts 单例）。
 * <p>
 * 单一入口：{@link #launch} 解析 → 注册运行 → <b>后台虚拟线程执行引擎</b> → 立即返回 runId；
 * {@link #kill}/{@link #list}/{@link #get}/{@link #shutdown} 供工具执行器与面板查询。
 * </p>
 * <p>
 * <b>依赖分层</b>：只依赖 domain 端口（{@link WorkflowScriptExecutorPort} 由 infra 引擎实现、
 * {@link WorkflowAgentPort} 由 {@link WorkflowAgentAdapter#forContext} 按会话构造），不 import
 * infra。 引擎进度事件经 {@link WorkflowProgressPublisher} 归约为快照。实现
 * {@link WorkflowOrchestratorPort} 供 infra 工具执行器经端口提交后台运行。
 * </p>
 */
@Component
public class WorkflowOrchestrator implements WorkflowOrchestratorPort {

	private static final Logger log = LoggerFactory.getLogger(WorkflowOrchestrator.class);

	/** 后台执行线程池（虚拟线程）。 */
	private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

	private final WorkflowScriptExecutorPort scriptExecutor;

	private final WorkflowAgentAdapter agentAdapter;

	private final WorkflowProgressPublisher publisher;

	/** 活跃运行：runId → 取消令牌（run 完成后移除；终态快照保留在 publisher）。 */
	private final Map<String, CompletableFuture<Void>> running = new ConcurrentHashMap<>();

	public WorkflowOrchestrator(WorkflowScriptExecutorPort scriptExecutor, WorkflowAgentAdapter agentAdapter,
			WorkflowProgressPublisher publisher) {
		this.scriptExecutor = scriptExecutor;
		this.agentAdapter = agentAdapter;
		this.publisher = publisher;
	}

	/**
	 * 启动工作流（后台执行，立即返回 runId）。
	 * @param req 启动请求
	 * @return 运行 ID
	 */
	public WorkflowLaunchResult launch(WorkflowLaunchRequest req) {
		String runId = req.runId() != null ? req.runId() : WorkflowRunIds.generate();
		CompletableFuture<Void> cancellation = req.cancellation() != null ? req.cancellation()
				: new CompletableFuture<>();
		running.put(runId, cancellation);

		// 注册 runId → sessionId，供进度事件桥接 SSE
		SessionId sessionId = req.callbacks() != null ? req.callbacks().currentSessionId() : null;
		publisher.register(runId, sessionId);

		WorkflowAgentPort agentPort = agentAdapter.forContext(req.callbacks(), req.workspace(), cancellation);
		WorkflowExecutionRequest execReq = new WorkflowExecutionRequest(req.scriptBody(), req.args(), runId,
				req.workflowName(), req.maxConcurrency(), null, null, null, req.resume(), req.journalPort(), agentPort,
				publisher, cancellation);

		executor.submit(() -> {
			try {
				scriptExecutor.execute(execReq);
			}
			catch (Throwable e) {
				log.warn("[WORKFLOW] 后台执行异常 (runId={}): {}", runId, e.getMessage());
			}
			finally {
				running.remove(runId);
			}
		});

		log.info("[WORKFLOW] 已启动 (runId={}, name={})", runId, req.workflowName());
		return new WorkflowLaunchResult(runId);
	}

	/** 取消指定运行（协作式；脚本在下一个 agent() 检查点感知取消 → killed）。 */
	public void kill(String runId) {
		CompletableFuture<Void> cancellation = running.get(runId);
		if (cancellation != null) {
			cancellation.complete(null);
			log.info("[WORKFLOW] 已请求取消 (runId={})", runId);
		}
	}

	/** 列出全部运行快照（含历史终态，按更新时间倒序）。 */
	public List<WorkflowRunSnapshot> list() {
		return publisher.list();
	}

	/** 查询单个运行快照。 */
	public WorkflowRunSnapshot get(String runId) {
		return publisher.get(runId);
	}

	/** 订阅快照变更（供前端/通知）。 */
	public Runnable subscribe(Runnable listener) {
		return publisher.subscribe(listener);
	}

	/** 进程退出/配置卸载时终止所有运行中的 workflow（幂等）。 */
	public void shutdown() {
		for (CompletableFuture<Void> cancellation : running.values()) {
			cancellation.complete(null);
		}
	}

}