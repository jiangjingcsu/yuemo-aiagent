package com.yuemo.ai.chat.starter.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.application.workflow.WorkflowAgentAdapter;
import com.yuemo.ai.chat.application.workflow.WorkflowOrchestrator;
import com.yuemo.ai.chat.application.workflow.WorkflowProgressPublisher;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowInput;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunSnapshot;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowEnded;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.WorkflowToolExecutor;

import tools.jackson.databind.json.JsonMapper;

/**
 * Workflow 工作流工具端到端集成测试（真装配：executor → orchestrator → Graal 引擎 → adapter）。
 * <p>
 * 覆盖：scriptPath 脚本全链路后台执行 → completed + 返回值；args 透传 + 多 agent + phase； resume 分歧重跑（命中
 * journal 的 agent 不重跑）；kill 协作式取消；WorkflowEnded SSE 事件发布。 子代理后端用 mock
 * {@link StreamCallbacks#onInvokeSubagent} 返回固定文本，不依赖真实 LLM。
 * </p>
 */
@DisplayName("Workflow 工作流端到端")
class WorkflowEndToEndTest {

	@TempDir
	Path tempDir;

	private StreamCallbacks callbacks;

	private WorkflowToolExecutor executor;

	private WorkflowOrchestrator orchestrator;

	private WorkflowProgressPublisher publisher;

	private List<Object> publishedEvents;

	private AtomicInteger subagentCalls;

	private static final SessionId SID = SessionId.of("ses_e2e");

	@BeforeEach
	void setUp() throws Exception {
		publishedEvents = new CopyOnWriteArrayList<>();
		subagentCalls = new AtomicInteger();

		// —— 子代理后端（mock callbacks，onInvokeSubagent 返回固定文本）——
		callbacks = mock(StreamCallbacks.class);
		when(callbacks.currentSessionId()).thenReturn(SID);
		when(callbacks.onInvokeSubagent(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
			.thenAnswer(inv -> {
				String prompt = inv.getArgument(1);
				subagentCalls.incrementAndGet();
				return new SubagentResult("echo:" + prompt, null);
			});

		// —— 真装配（不经 Spring）——
		AgentRegistry agentRegistry = mock(AgentRegistry.class);
		ToolRegistry toolRegistry = mock(ToolRegistry.class);
		when(toolRegistry.allToolNames())
			.thenReturn(Set.of("Read", "Write", "Bash", "AskUserQuestion", "Agent", "Workflow", "WebSearch"));
		WorkflowAgentAdapter agentAdapter = new WorkflowAgentAdapter(agentRegistry, toolRegistry,
				JsonMapper.builder().build());
		EventPublisher eventPublisher = (event, sessionId) -> publishedEvents.add(event);
		publisher = new WorkflowProgressPublisher(eventPublisher);
		com.yuemo.ai.chat.domain.port.workflow.WorkflowScriptExecutorPort scriptExecutor = new com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine.GraalWorkflowScriptExecutor();
		orchestrator = new WorkflowOrchestrator(scriptExecutor, agentAdapter, publisher);
		executor = new WorkflowToolExecutor(orchestrator);
	}

	@Test
	void scriptPath脚本全链路后台执行到completed() throws Exception {
		Path scriptFile = tempDir.resolve("research.js");
		Files.writeString(scriptFile, scriptBody());

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, null, "research.js", null), ctx());

		assertThat(result.isSuccess()).isTrue();
		String runId = extractRunId(result.text());
		assertThat(runId).startsWith("wf_");

		WorkflowRunSnapshot snap = awaitStatus(runId, WorkflowRunStatus.COMPLETED);
		assertThat(subagentCalls.get()).isEqualTo(2);
		// 返回值：{ a: "echo:分析主题X", b: "echo:分析主题Y" }
		assertThat(snap.returnValue()).isInstanceOf(Map.class);
		Map<?, ?> out = (Map<?, ?>) snap.returnValue();
		assertThat(out.get("a")).isEqualTo("echo:分析主题X");
		assertThat(out.get("b")).isEqualTo("echo:分析主题Y");
		// phase 已记录
		assertThat(snap.phases()).contains("scan", "write");

		// WorkflowEnded 事件已发布
		boolean ended = publishedEvents.stream()
			.anyMatch(
					e -> e instanceof WorkflowEnded we && "completed".equals(we.status()) && runId.equals(we.runId()));
		assertThat(ended).isTrue();
	}

	@Test
	void resume分歧重跑仅重跑变更agent() throws Exception {
		Path scriptFile = tempDir.resolve("iter.js");
		Files.writeString(scriptFile, "const a = await agent('A')\nconst b = await agent('B')\nreturn {a,b}");
		ToolExecutionResult first = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, null, "iter.js", null), ctx());
		String runId = extractRunId(first.text());
		awaitStatus(runId, WorkflowRunStatus.COMPLETED);
		assertThat(subagentCalls.get()).isEqualTo(2);

		// 改脚本：A 保留（命中 journal），B 改为 C（分歧重跑）
		Files.writeString(scriptFile, "const a = await agent('A')\nconst c = await agent('C')\nreturn {a,c}");
		subagentCalls.set(0);
		ToolExecutionResult resume = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, runId, null, "iter.js", null), ctx());
		assertThat(resume.isSuccess()).isTrue();

		// resume 与首次共用 runId，快照会被覆盖；等待 C 真正执行且快照含新返回值（避免拿到首次旧快照）
		WorkflowRunSnapshot snap = awaitValue(runId, s -> s.returnValue() instanceof Map<?, ?> m && m.containsKey("c"));
		// A 命中 journal 不重跑（返回缓存 echo:A），仅 C 重跑
		assertThat(subagentCalls.get()).isEqualTo(1);
		Map<?, ?> out = (Map<?, ?>) snap.returnValue();
		assertThat(out.get("a")).isEqualTo("echo:A");
		assertThat(out.get("c")).isEqualTo("echo:C");
	}

	@Test
	void args透传与schema结构化输出() throws Exception {
		Path scriptFile = tempDir.resolve("args.js");
		Files.writeString(scriptFile,
				"""
						phase('research')
						const r = await agent('调研', { label: '角度', schema: { type: 'object', properties: { angle: { type: 'string' } } } })
						return { topic: args.topic, angle: r.angle }
						""");
		// onInvokeSubagent 带 schema 时返回 JSON（fenced）
		when(callbacks.onInvokeSubagent(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
			.thenAnswer(inv -> {
				subagentCalls.incrementAndGet();
				return new SubagentResult("```json\n{\"angle\":\"边缘计算\"}\n```", null);
			});

		ToolExecutionResult result = executor.execute(
				new WorkflowDecision.ExecuteWorkflow(Map.of("topic", "AI"), null, null, null, "args.js", null), ctx());
		String runId = extractRunId(result.text());

		WorkflowRunSnapshot snap = awaitStatus(runId, WorkflowRunStatus.COMPLETED);
		Map<?, ?> out = (Map<?, ?>) snap.returnValue();
		assertThat(out.get("topic")).isEqualTo("AI");
		assertThat(out.get("angle")).isEqualTo("边缘计算");
	}

	@Test
	void kill后台运行状态为killed() throws Exception {
		Path scriptFile = tempDir.resolve("slow.js");
		Files.writeString(scriptFile, "const a = await agent('SLOW')\nconst b = await agent('X')\nreturn {a,b}");
		when(callbacks.onInvokeSubagent(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any()))
			.thenAnswer(inv -> {
				subagentCalls.incrementAndGet();
				try {
					Thread.sleep(300);
				}
				catch (InterruptedException ignored) {
				}
				return new SubagentResult("echo:" + inv.getArgument(1), null);
			});

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, null, "slow.js", null), ctx());
		String runId = extractRunId(result.text());

		awaitStatus(runId, WorkflowRunStatus.RUNNING);
		orchestrator.kill(runId);
		awaitStatus(runId, WorkflowRunStatus.KILLED);
	}

	// ------------------------------------------------------------------------
	// 内部工具
	// ------------------------------------------------------------------------

	private ToolExecutionContext ctx() {
		ToolConfigPort toolConfigPort = mock(ToolConfigPort.class);
		when(toolConfigPort.workflow()).thenReturn(new ToolConfigPort.Workflow(524288));
		Workspace workspace = mock(Workspace.class);
		when(workspace.cwd()).thenReturn(tempDir);
		when(workspace.resolveSafe("research.js")).thenReturn(tempDir.resolve("research.js"));
		when(workspace.resolveSafe("iter.js")).thenReturn(tempDir.resolve("iter.js"));
		when(workspace.resolveSafe("args.js")).thenReturn(tempDir.resolve("args.js"));
		when(workspace.resolveSafe("slow.js")).thenReturn(tempDir.resolve("slow.js"));
		return new ToolExecutionContext(request(workspace), toolConfigPort, callbacks);
	}

	@SuppressWarnings("unchecked")
	private ToolCallRequest<WorkflowInput> request(Workspace workspace) {
		return new ToolCallRequest<>(new WorkflowInput(null, null, null, null, null, null, null, null), "", "call_e2e",
				workspace, null, 0);
	}

	private static String scriptBody() {
		return """
				export const meta = { name: "research", description: "调研", phases: ["scan", "write"] };
				phase('scan')
				const a = await agent('分析主题X', { label: '角度1' })
				const b = await agent('分析主题Y')
				phase('write')
				return { a, b }
				""";
	}

	private static String extractRunId(String text) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("run_id:\\s*(wf_[a-z0-9-]+)").matcher(text);
		if (!m.find()) {
			throw new AssertionError("未从结果提取到 run_id: " + text);
		}
		return m.group(1);
	}

	private WorkflowRunSnapshot awaitStatus(String runId, WorkflowRunStatus expected) {
		long deadline = System.currentTimeMillis() + Duration.ofSeconds(15).toMillis();
		while (System.currentTimeMillis() < deadline) {
			WorkflowRunSnapshot snap = orchestrator.get(runId);
			if (snap != null && snap.status() == expected) {
				return snap;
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
		throw new AssertionError("运行未在超时内达到 " + expected + "（实际 " + (snap != null ? snap.status() : "无快照") + "，error="
				+ (snap != null ? snap.error() : "?") + "）");
	}

	/** 轮询等待快照满足谓词（resume 场景避免拿到旧快照）。 */
	private WorkflowRunSnapshot awaitValue(String runId, java.util.function.Predicate<WorkflowRunSnapshot> pred) {
		long deadline = System.currentTimeMillis() + Duration.ofSeconds(15).toMillis();
		while (System.currentTimeMillis() < deadline) {
			WorkflowRunSnapshot snap = orchestrator.get(runId);
			if (snap != null && pred.test(snap)) {
				return snap;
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
		throw new AssertionError("快照未在超时内满足谓词（status=" + (snap != null ? snap.status() : "无快照") + "，returnValue="
				+ (snap != null ? snap.returnValue() : "?") + "）");
	}

}