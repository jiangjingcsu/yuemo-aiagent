package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowInput;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowLaunchResult;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowOrchestratorPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;

/**
 * {@link WorkflowToolExecutor} 工具执行器测试。
 * <p>
 * 覆盖：脚本解析成功 → 后台 launch（captor 校验 meta 剥离 / resume / maxConcurrency 透传）、 脚本校验失败 → 返回错误且不
 * launch、scriptPath 读取、resume 透传。
 * </p>
 */
@DisplayName("Workflow 工具执行器")
class WorkflowToolExecutorTest {

	@TempDir
	Path tempDir;

	private WorkflowOrchestratorPort orchestrator;

	private ToolConfigPort toolConfigPort;

	private StreamCallbacks callbacks;

	private Workspace workspace;

	private WorkflowToolExecutor executor;

	@BeforeEach
	void setUp() {
		orchestrator = mock(WorkflowOrchestratorPort.class);
		toolConfigPort = mock(ToolConfigPort.class);
		callbacks = mock(StreamCallbacks.class);
		workspace = mock(Workspace.class);
		ToolConfigPort.Workflow workflowCfg = new ToolConfigPort.Workflow(524288);
		when(toolConfigPort.workflow()).thenReturn(workflowCfg);
		when(workspace.cwd()).thenReturn(tempDir);
		when(orchestrator.launch(any())).thenReturn(new WorkflowLaunchResult("wf_xxx"));
		executor = new WorkflowToolExecutor(orchestrator);
	}

	private ToolExecutionContext ctx() {
		return new ToolExecutionContext(request(null, null, null, null, null, null, null), toolConfigPort, callbacks);
	}

	private ToolCallRequest<WorkflowInput> request(Object args, String name, String resumeFromRunId, String script,
			String scriptPath, String title, Integer maxConcurrency) {
		return new ToolCallRequest<>(
				new WorkflowInput(args, null, name, resumeFromRunId, script, scriptPath, title, maxConcurrency), "",
				"call_1", workspace, null, 0);
	}

	@Test
	void 脚本解析成功后台启动并剥离meta() {
		String script = """
				export const meta = { name: "x", description: "y" };
				const a = await agent('A')
				return a
				""";

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, script, null, null), ctx());

		assertThat(result.isSuccess()).isTrue();
		org.mockito.ArgumentCaptor<WorkflowLaunchRequest> captor = org.mockito.ArgumentCaptor
			.forClass(WorkflowLaunchRequest.class);
		verify(orchestrator).launch(captor.capture());
		// meta 已剥离，函数体保留
		assertThat(captor.getValue().scriptBody()).doesNotContain("export const meta").contains("await agent('A')");
		assertThat(captor.getValue().resume()).isFalse();
		assertThat(captor.getValue().maxConcurrency()).isNull();
	}

	@Test
	void maxConcurrency透传() {
		String script = "return 1";

		executor.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, script, null, 6), ctx());

		org.mockito.ArgumentCaptor<WorkflowLaunchRequest> captor = org.mockito.ArgumentCaptor
			.forClass(WorkflowLaunchRequest.class);
		verify(orchestrator).launch(captor.capture());
		assertThat(captor.getValue().maxConcurrency()).isEqualTo(6);
	}

	@Test
	void resume透传() {
		String script = "return 1";

		executor.execute(new WorkflowDecision.ExecuteWorkflow(null, null, "wf_abc123", script, null, null), ctx());

		org.mockito.ArgumentCaptor<WorkflowLaunchRequest> captor = org.mockito.ArgumentCaptor
			.forClass(WorkflowLaunchRequest.class);
		verify(orchestrator).launch(captor.capture());
		assertThat(captor.getValue().resume()).isTrue();
		assertThat(captor.getValue().runId()).isEqualTo("wf_abc123");
	}

	@Test
	void 脚本校验失败返回错误且不launch() {
		String badScript = "import fs from 'node:fs'\nphase('a')";

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, badScript, null, null), ctx());

		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("不支持 import");
		verify(orchestrator, never()).launch(any());
	}

	@Test
	void scriptPath模式读取文件并启动() throws Exception {
		Path scriptFile = tempDir.resolve("wf.js");
		java.nio.file.Files.writeString(scriptFile, "return 1");
		when(workspace.resolveSafe("wf.js")).thenReturn(scriptFile);

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, null, "wf.js", null), ctx());

		assertThat(result.isSuccess()).isTrue();
		verify(orchestrator).launch(any());
	}

	@Test
	void 脚本超长返回错误() {
		String longScript = "x".repeat(524289);

		ToolExecutionResult result = executor
			.execute(new WorkflowDecision.ExecuteWorkflow(null, null, null, longScript, null, null), ctx());

		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("超出上限");
		verify(orchestrator, never()).launch(any());
	}

}