package com.yuemo.ai.chat.application.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.executor.SubagentResult;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowAgentPort;

import tools.jackson.databind.json.JsonMapper;

/**
 * {@link WorkflowAgentAdapter} 单元测试。
 * <p>
 * 覆盖白名单硬约束（排除 AskUserQuestion/InvokeAgent/Workflow）、schema 模式 prompt 改写与 JSON 提取、无 schema
 * 纯文本返回、dead 判定（无 JSON / 后端异常）。
 * </p>
 */
@DisplayName("工作流子代理适配器")
class WorkflowAgentAdapterTest {

	private AgentRegistry agentRegistry;

	private ToolRegistry toolRegistry;

	private StreamCallbacks callbacks;

	private Workspace workspace;

	private WorkflowAgentAdapter adapter;

	@BeforeEach
	void setUp() {
		agentRegistry = mock(AgentRegistry.class);
		toolRegistry = mock(ToolRegistry.class);
		callbacks = mock(StreamCallbacks.class);
		workspace = mock(Workspace.class);
		when(toolRegistry.allToolNames())
			.thenReturn(Set.of("Read", "Write", "Bash", "AskUserQuestion", "Agent", "Workflow", "WebSearch"));
		adapter = new WorkflowAgentAdapter(agentRegistry, toolRegistry, JsonMapper.builder().build());
	}

	@Test
	void 无schema返回纯文本() {
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenReturn(new SubagentResult("分析完成", null));

		WorkflowAgentPort port = adapter.forContext(callbacks, workspace, new CompletableFuture<>());
		AgentRunResult result = port.run(new WorkflowAgentPort.WorkflowAgentCall("分析X", null, null, null, null));

		assertThat(result).isInstanceOf(AgentRunResult.Ok.class);
		assertThat(((AgentRunResult.Ok) result).output()).isEqualTo("分析完成");
	}

	@Test
	void 白名单排除元工具() {
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenReturn(new SubagentResult("ok", null));

		adapter.forContext(callbacks, workspace, new CompletableFuture<>())
			.run(new WorkflowAgentPort.WorkflowAgentCall("x", null, null, null, null));

		org.mockito.ArgumentCaptor<ToolWhitelist> captor = org.mockito.ArgumentCaptor.forClass(ToolWhitelist.class);
		verify(callbacks).onInvokeSubagent(any(), any(), captor.capture(), anyInt(), any());
		assertThat(captor.getValue().allowedToolNames()).contains("Read", "Write", "Bash", "WebSearch")
			.doesNotContain("AskUserQuestion", "Agent", "Workflow");
	}

	@Test
	void schema模式改写prompt并提取JSON对象() {
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenReturn(new SubagentResult("```json\n{\"angle\":\"原理\",\"findings\":[{\"claim\":\"x\"}]}\n```", null));

		WorkflowAgentPort port = adapter.forContext(callbacks, workspace, new CompletableFuture<>());
		Map<String, Object> schema = Map.of("type", "object", "properties", Map.of("angle", Map.of("type", "string")));
		AgentRunResult result = port.run(new WorkflowAgentPort.WorkflowAgentCall("调研", schema, null, null, null));

		assertThat(result).isInstanceOf(AgentRunResult.Ok.class);
		Object out = ((AgentRunResult.Ok) result).output();
		assertThat(out).isInstanceOf(Map.class);
		Map<?, ?> parsed = (Map<?, ?>) out;
		assertThat(parsed.get("angle")).isEqualTo("原理");
	}

	@Test
	void schema模式无JSON判dead() {
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenReturn(new SubagentResult("我只完成了部分工作，没有输出 JSON", null));

		WorkflowAgentPort port = adapter.forContext(callbacks, workspace, new CompletableFuture<>());
		Map<String, Object> schema = Map.of("type", "object");
		AgentRunResult result = port.run(new WorkflowAgentPort.WorkflowAgentCall("调研", schema, null, null, null));

		assertThat(result).isInstanceOf(AgentRunResult.Dead.class);
		assertThat(((AgentRunResult.Dead) result).reason()).isEqualTo(AgentRunResult.DeadReason.NO_STRUCTURED_OUTPUT);
	}

	@Test
	void agentType指定时查AgentRegistry() {
		AgentDefinition custom = new AgentDefinition("custom", "custom", "自定义子代理", "系统提示词", 30,
				com.yuemo.ai.chat.domain.enums.AgentMode.SUBAGENT);
		when(agentRegistry.findByName("custom", workspace)).thenReturn(java.util.Optional.of(custom));
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenReturn(new SubagentResult("ok", null));

		adapter.forContext(callbacks, workspace, new CompletableFuture<>())
			.run(new WorkflowAgentPort.WorkflowAgentCall("x", null, null, null, "custom"));

		verify(callbacks).onInvokeSubagent(eq(custom), any(), any(), anyInt(), any());
	}

	@Test
	void 后端异常判dead() {
		when(callbacks.onInvokeSubagent(any(), any(), any(), anyInt(), any()))
			.thenThrow(new IllegalStateException("子代理崩溃"));

		WorkflowAgentPort port = adapter.forContext(callbacks, workspace, new CompletableFuture<>());
		AgentRunResult result = port.run(new WorkflowAgentPort.WorkflowAgentCall("x", null, null, null, null));

		assertThat(result).isInstanceOf(AgentRunResult.Dead.class);
		assertThat(((AgentRunResult.Dead) result).reason()).isEqualTo(AgentRunResult.DeadReason.RUN_AGENT_THREW);
	}

}