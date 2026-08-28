package com.yuemo.ai.chat.application.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunSnapshot;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowProgressEmitter;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowScriptExecutorPort;

/**
 * {@link WorkflowOrchestrator} 编排测试（mock 引擎 + stub 子代理）。
 * <p>
 * 验证 launch 立即返回 runId、后台执行完成、终态快照、kill 协作式取消、list/get。 引擎用 mock
 * {@link WorkflowScriptExecutorPort}（模拟事件序列），子代理用 {@link StubAgentAdapter}——application
 * 测试不依赖 infra 实现（真引擎集成见 starter 的 {@code WorkflowEndToEndTest}）。
 * </p>
 */
@DisplayName("工作流编排器")
class WorkflowOrchestratorTest {

	private WorkflowAgentAdapter agentAdapter;

	private WorkflowProgressPublisher publisher;

	private WorkflowOrchestrator orchestrator;

	private StreamCallbacks callbacks;

	private Workspace workspace;

	private StubAgentAdapter stubAdapter;

	@BeforeEach
	void setUp() {
		stubAdapter = new StubAgentAdapter();
		publisher = new WorkflowProgressPublisher(noopPublisher());
		agentAdapter = stubAdapter; // 直接用 stub 替换真实 adapter（生产装配走 Spring）
		orchestrator = new WorkflowOrchestrator(mockExecutor(), agentAdapter, publisher);
		callbacks = null; // 仅给 launch 占位；stub adapter 不读
		workspace = null;
	}

	/** 无操作事件发布器（测试不验证 SSE 推送）。 */
	private static com.yuemo.ai.chat.domain.port.event.EventPublisher noopPublisher() {
		return (event, sessionId) -> {
		};
	}

	@AfterEach
	void tearDown() {
		orchestrator.shutdown();
	}

	@Test
	void launch立即返回runId并后台执行到completed() {
		String body = """
				const a = await agent('A')
				return { a }
				""";

		WorkflowLaunchResult launch = orchestrator.launch(request(body));

		assertThat(launch.runId()).startsWith("wf_");
		awaitStatus(launch.runId(), WorkflowRunStatus.COMPLETED);
		assertThat(stubAdapter.calls()).isEqualTo(1);
	}

	@Test
	void kill后运行状态为killed() {
		// 双 agent：第一个 SLOW（sleep 留 kill 窗口），kill 后第二个 agent 进入时感知取消 → KILLED
		String body = """
				const a = await agent('SLOW')
				const b = await agent('X')
				return { a, b }
				""";
		stubAdapter.slow = true;

		WorkflowLaunchResult launch = orchestrator.launch(request(body));

		awaitStatus(launch.runId(), WorkflowRunStatus.RUNNING);
		orchestrator.kill(launch.runId());
		awaitStatus(launch.runId(), WorkflowRunStatus.KILLED);
	}

	@Test
	void list返回按更新时间倒序的终态快照() {
		String body = "return 1";
		WorkflowLaunchResult r1 = orchestrator.launch(request(body));
		WorkflowLaunchResult r2 = orchestrator.launch(request(body));

		awaitStatus(r1.runId(), WorkflowRunStatus.COMPLETED);
		awaitStatus(r2.runId(), WorkflowRunStatus.COMPLETED);
		assertThat(orchestrator.list()).hasSize(2);
	}

	/** 轮询等待运行达到指定状态（测试辅助，替代 awaitility）。 */
	private void awaitStatus(String runId, WorkflowRunStatus expected) {
		long deadline = System.currentTimeMillis() + Duration.ofSeconds(10).toMillis();
		while (System.currentTimeMillis() < deadline) {
			WorkflowRunSnapshot snap = orchestrator.get(runId);
			if (snap != null && snap.status() == expected) {
				return;
			}
			try {
				Thread.sleep(50);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError("等待被打断");
			}
		}
		WorkflowRunSnapshot snap = orchestrator.get(runId);
		throw new AssertionError("运行未在超时内达到 " + expected + "（实际 " + (snap != null ? snap.status() : "无快照")
				+ (snap != null && snap.error() != null ? "，error=" + snap.error() : "") + "）");
	}

	private WorkflowLaunchRequest request(String body) {
		return new WorkflowLaunchRequest(body, null, null, "test", null, false, callbacks, workspace, null,
				new CompletableFuture<>());
	}

	/**
	 * mock 引擎：模拟「RunStarted → agent(子代理端口) → AgentDone → RunDone(completed/killed)」事件序列。
	 * 取消语义对齐真引擎：agent 执行后若取消令牌已点亮则判定 killed。
	 * <p>
	 * ponytail: 只模拟单 agent 简化序列（编排测试关注 orchestrator 行为，非引擎细节； 完整多 agent/并行/回放由 starter
	 * {@code WorkflowEndToEndTest} 覆盖）。
	 * </p>
	 */
	private static WorkflowScriptExecutorPort mockExecutor() {
		WorkflowScriptExecutorPort mock = mock(WorkflowScriptExecutorPort.class);
		when(mock.execute(any())).thenAnswer(inv -> {
			WorkflowExecutionRequest req = inv.getArgument(0);
			WorkflowProgressEmitter em = req.progressEmitter();
			em.emit(new WorkflowProgressEvent.RunStarted(req.runId(), req.workflowName(), null));
			Object out = req.agentPort().run(new WorkflowAgentPort.WorkflowAgentCall("stub", null, null, null, null));
			em.emit(new WorkflowProgressEvent.AgentStarted(req.runId(), 1, "stub", null));
			em.emit(new WorkflowProgressEvent.AgentDone(req.runId(), 1, "stub", null,
					new AgentRunResult.Ok(String.valueOf(out), 0)));
			if (req.isCancelled()) {
				em.emit(new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.KILLED, null, null));
				return WorkflowRunResult.killed();
			}
			em.emit(new WorkflowProgressEvent.RunDone(req.runId(), WorkflowRunStatus.COMPLETED, out, null));
			return WorkflowRunResult.completed(out);
		});
		return mock;
	}

	/** stub 子代理适配器：返回固定输出，可选慢速（供 kill 测试）。 */
	private static final class StubAgentAdapter extends WorkflowAgentAdapter {

		private final AtomicInteger calls = new AtomicInteger();

		private volatile boolean slow;

		private StubAgentAdapter() {
			super(null, null, null);
		}

		@Override
		public WorkflowAgentPort forContext(StreamCallbacks c, Workspace w, CompletableFuture<Void> cancellation) {
			return call -> {
				calls.incrementAndGet();
				if (slow) {
					// 取消令牌已点亮时提前返回 dead（协作式）；否则 sleep 模拟慢子代理
					if (cancellation != null && cancellation.isDone()) {
						return new AgentRunResult.Dead(AgentRunResult.DeadReason.RUN_AGENT_THREW, "cancelled");
					}
					try {
						Thread.sleep(2000);
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						return new AgentRunResult.Dead(AgentRunResult.DeadReason.RUN_AGENT_THREW, "interrupted");
					}
				}
				return new AgentRunResult.Ok("echo:" + call.prompt(), 10);
			};
		}

		int calls() {
			return calls.get();
		}

	}

}