package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.JournalEntry;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowExecutionRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.FileWorkflowJournalStore;

/**
 * {@link GraalWorkflowScriptExecutor} 引擎测试（冒烟 / 沙箱 / 预算 / resume / 分歧截断）。
 * <p>
 * agent() 后端使用内存 stub（记录调用次数并返回固定输出）；journal 用真 {@link FileWorkflowJournalStore}（temp
 * 目录）。
 * </p>
 */
@DisplayName("GraalJS 工作流执行引擎")
class GraalWorkflowScriptExecutorTest {

	private static final GraalWorkflowScriptExecutor EXECUTOR = new GraalWorkflowScriptExecutor();

	@TempDir
	Path tempDir;

	private FileWorkflowJournalStore journalStore;

	private StubAgentPort agentPort;

	private List<WorkflowProgressEvent> events;

	@BeforeEach
	void setUp() {
		journalStore = new FileWorkflowJournalStore(tempDir.resolve("runs"));
		agentPort = new StubAgentPort();
		events = new ArrayList<>();
	}

	@Test
	void 冒烟顺序执行agent与phase与log并返回对象() {
		String body = """
				phase('P1')
				log('开始')
				const a = await agent('任务A', { label: 'A' })
				const b = await agent('任务B')
				phase('P2')
				return { a, b, total: 2 }
				""";

		WorkflowRunResult result = run(body, req -> req);

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(result.error()).isNull();
		Map<?, ?> out = (Map<?, ?>) result.returnValue();
		assertThat(out.get("a")).isEqualTo("echo:任务A");
		assertThat(out.get("b")).isEqualTo("echo:任务B");
		assertThat(out.get("total")).isEqualTo(2L);
		assertThat(agentPort.calls()).isEqualTo(2);
		// phase 事件序列：P1 started → P1 done → P2 started
		List<String> phases = events.stream()
			.filter(e -> e instanceof WorkflowProgressEvent.PhaseStarted)
			.map(e -> ((WorkflowProgressEvent.PhaseStarted) e).phase())
			.toList();
		assertThat(phases).containsExactly("P1", "P2");
	}

	@Test
	void args全局透传() {
		String body = "return args.topic";
		Map<String, Object> args = Map.of("topic", "Edge Computing");

		WorkflowRunResult result = run(body,
				req -> new WorkflowExecutionRequest(req.scriptBody(), args, "run-args", "args-test", null, null, null,
						null, false, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>()));

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(result.returnValue()).isEqualTo("Edge Computing");
	}

	@Test
	void 沙箱拦截MathRandom抛错导致失败() {
		String body = "const x = Math.random()\nreturn x";

		WorkflowRunResult result = run(body, req -> req);

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.FAILED);
		assertThat(result.error()).contains("Math.random");
	}

	@Test
	void 沙箱拦截无参newDate抛错() {
		String body = "const d = new Date()\nreturn String(d)";

		WorkflowRunResult result = run(body, req -> req);

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.FAILED);
		assertThat(result.error()).contains("Date");
	}

	@Test
	void 带参newDate允许() {
		String body = "const d = new Date(0)\nreturn d.getUTCFullYear()";

		WorkflowRunResult result = run(body, req -> req);

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(result.returnValue()).isEqualTo(1970L);
	}

	@Test
	void 预算耗尽导致失败() {
		// stub 每次输出 10 tokens；预算上限 10 → 第二个 agent 的 assertCanSpend 抛 BudgetExhausted
		String body = """
				await agent('A')
				await agent('B')
				return 'done'
				""";

		WorkflowRunResult result = run(body,
				req -> new WorkflowExecutionRequest(req.scriptBody(), null, "run-1", "budget", null, null, null, 10L,
						false, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>()));

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.FAILED);
		assertThat(result.error()).contains("预算");
	}

	@Test
	void resume命中journal不重跑() {
		String body = """
				const a = await agent('X')
				const b = await agent('Y')
				return { a, b }
				""";
		// 首次运行：两个 agent 落盘 journal
		WorkflowRunResult first = run(body, req -> withRunId(req, "run-resume"));
		assertThat(first.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(agentPort.calls()).isEqualTo(2);

		// resume：命中 journal，不重新调用 agent
		agentPort.reset();
		WorkflowRunResult second = run(body,
				req -> new WorkflowExecutionRequest(req.scriptBody(), null, "run-resume", "wf", null, null, null, null,
						true, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>()));

		assertThat(second.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(agentPort.calls()).isZero();
		assertThat(second.returnValue()).isEqualTo(first.returnValue());
	}

	@Test
	void 分歧截断journal后live重跑() {
		String firstBody = """
				return await agent('X')
				""";
		WorkflowRunResult first = run(firstBody, req -> withRunId(req, "run-divergence"));
		assertThat(first.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		assertThat(agentPort.calls()).isEqualTo(1);

		// 脚本第 2 个 agent 从 Y 改为 Z：前一个命中，第二个分歧 → 截断重跑
		agentPort.reset();
		String secondBody = """
				await agent('X')
				return await agent('Z')
				""";
		WorkflowRunResult second = run(secondBody,
				req -> new WorkflowExecutionRequest(req.scriptBody(), null, "run-divergence", "wf", null, null, null,
						null, true, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>()));

		assertThat(second.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		// X 命中 journal，只重新执行 Z
		assertThat(agentPort.calls()).isEqualTo(1);
		// journal 已截断重写：只剩 X 与 Z
		List<JournalEntry> journal = journalStore.read("run-divergence");
		assertThat(journal).hasSize(2);
		assertThat(journal.get(0).result()).isInstanceOf(AgentRunResult.Ok.class);
	}

	@Test
	void parallel屏障与pipeline链式() {
		// v1 执行模型：hook 同步阻塞，parallel 各 thunk 串行推进（语义正确，并行见 Phase 3 事件循环）
		String body = """
				const r = await parallel([
				  () => agent('A'),
				  () => agent('B'),
				])
				const p = await pipeline([1, 2], x => x * 10, prev => prev + 1)
				return { r, p }
				""";

		WorkflowRunResult result = run(body, req -> req);

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.COMPLETED);
		Map<?, ?> out = (Map<?, ?>) result.returnValue();
		assertThat(out.get("r")).isEqualTo(List.of("echo:A", "echo:B"));
		assertThat(out.get("p")).isEqualTo(List.of(11L, 21L));
		assertThat(agentPort.calls()).isEqualTo(2);
	}

	@Test
	void agent总数上限约束() {
		String body = """
				await agent('A')
				await agent('B')
				await agent('C')
				""";

		WorkflowRunResult result = run(body, req -> new WorkflowExecutionRequest(req.scriptBody(), null, "run-1", "cap",
				null, 2, null, null, false, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>()));

		assertThat(result.status()).isEqualTo(WorkflowRunStatus.FAILED);
		assertThat(result.error()).contains("总数上限");
	}

	// ------------------------------------------------------------------------
	// 内部工具
	// ------------------------------------------------------------------------

	private WorkflowRunResult run(String body, java.util.function.UnaryOperator<WorkflowExecutionRequest> adjust) {
		WorkflowExecutionRequest base = new WorkflowExecutionRequest(body, null, "run-1", "wf", null, null, null, null,
				false, journalStore, agentPort, e -> events.add(e), new CompletableFuture<>());
		return EXECUTOR.execute(adjust.apply(base));
	}

	private static WorkflowExecutionRequest withRunId(WorkflowExecutionRequest req, String runId) {
		return new WorkflowExecutionRequest(req.scriptBody(), req.args(), runId, req.workflowName(),
				req.maxConcurrency(), req.maxTotalAgents(), req.maxItemsPerCall(), req.budgetTotal(), req.resume(),
				req.journalPort(), req.agentPort(), req.progressEmitter(), req.cancellation());
	}

	/** 内存 stub：每次调用返回固定输出（outputTokens=10）。 */
	private static final class StubAgentPort implements WorkflowAgentPort {

		private final AtomicInteger calls = new AtomicInteger();

		@Override
		public AgentRunResult run(WorkflowAgentCall call) {
			calls.incrementAndGet();
			String suffix = call.agentType() != null ? "@" + call.agentType() : "";
			return new AgentRunResult.Ok("echo:" + call.prompt() + suffix, 10);
		}

		int calls() {
			return calls.get();
		}

		void reset() {
			calls.set(0);
		}

	}

}