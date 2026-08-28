package com.yuemo.ai.chat.infrastructure.ai.tool.executor.executeextratool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.executeextratool.ExecuteExtraToolDecision;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.ToolGateResult;
import com.yuemo.ai.chat.domain.port.registry.McpClientManager;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;

import tools.jackson.databind.ObjectMapper;

/**
 * {@link ExecuteExtraToolToolExecutor} 中转执行逻辑单元测试。
 * <p>
 * 覆盖已加载工具拦截与隐藏工具委托执行两条主路径：
 * </p>
 * <ul>
 * <li>已加载工具拦截：已注入 tools 数组的工具（经 {@code callbacks.isLoadedTool} 判定，如内置核心工具 Read）被拦截，返回
 * {@code EXECUTION_FAILED} 并提示 直接调用，且不查询回调、不委托执行（快速失败）。</li>
 * <li>隐藏工具委托：未注入 tools 数组的工具经 onToolGate 权限门禁放行后委托目标 callback 执行，返回
 * {@code successReported}（跳过外层上报）。</li>
 * <li>目标工具不存在：返回 {@code EXECUTION_FAILED} 并引导 SearchExtraTools 发现。</li>
 * <li>必填参数校验：目标工具 inputSchema 声明了 {@code required} 时，params 缺必填参数（含值为 null）返回
 * {@code EXECUTION_FAILED} 并列出缺失参数、引导 {@code select:} 补查，且不委托执行；无 {@code required} 约束 或
 * schema 缺失时跳过校验。</li>
 * <li>MCP 可用性细分：目标工具查不到且其所属 server 处于未连接状态（FAILED/NEEDS_AUTH/DISABLED/CONNECTING）时，
 * 返回「server 不可用」提示而非「工具不存在」；server 已连接但工具不存在、server 未注册或匹配歧义时仍按「不存在」处理。</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：mock {@link ToolCallbackProvider}（getTools）、{@link StreamCallbacks}
 * （isLoadedTool / onToolGate 放行），构造 {@link ExecuteExtraToolDecision.ExecuteTool} 调
 * {@code execute}。已加载工具路径不触碰回调查询，隐藏工具路径使用 mock 上下文。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExecuteExtraToolToolExecutorTest {

	@Mock
	private ToolCallbackProvider toolCallbackProvider;

	@Mock
	private ToolCallback readCb;

	@Mock
	private ToolCallback slackSendCb;

	@Mock
	private ToolCallRequest<?> toolCallRequest;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	@Mock
	private McpClientManager mcpClientManager;

	private ExecuteExtraToolToolExecutor executor;

	@BeforeEach
	void setUp() {
		// 已加载工具（内置核心工具 Read、alwaysLoad MCP 工具）经 isLoadedTool 判定为已注入 tools 数组
		when(streamCallbacks.isLoadedTool("Read")).thenReturn(true);
		when(streamCallbacks.isLoadedTool("mcp__core__always")).thenReturn(true);
		// 隐藏工具（MCP 非 alwaysLoad）委托路径：getTools 返回目标回调，onToolGate 放行，callback.call 返回文本
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of(slackSendCb));
		when(slackSendCb.call(anyString(), any(ToolContext.class))).thenReturn("sent");
		when(streamCallbacks.onToolGate(anyString(), anyString(), anyString(), any(), any(), any(Optional.class)))
			.thenReturn(ToolGateResult.proceed());

		executor = new ExecuteExtraToolToolExecutor(toolCallbackProvider, new ObjectMapper(), mcpClientManager);
	}

	/** 构造执行上下文（ExecuteExtraTool 仅用 toolUseId 与 callbacks.onToolGate）。 */
	private ToolExecutionContext ctx() {
		when(toolCallRequest.toolUseId()).thenReturn("tool-use-1");
		return new ToolExecutionContext(toolCallRequest, toolConfigPort, streamCallbacks);
	}

	/** 执行一次中转调用并返回结果。 */
	private ToolExecutionResult execute(String toolName) {
		return executor.execute(new ExecuteExtraToolDecision.ExecuteTool(toolName, Map.of()), ctx());
	}

	// ============ 已加载工具拦截 ============

	@Test
	void execute_内置核心工具_拦截提示直接调用() {
		ToolExecutionResult result = execute("Read");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("工具 'Read' 已加载到工具列表，请直接调用");
		assertThat(result.text()).contains("ExecuteExtraTool");
	}

	@Test
	void execute_内置核心工具_快速失败不查询回调不委托执行() {
		execute("Read");
		verify(toolCallbackProvider, never()).getTools(any());
		verify(slackSendCb, never()).call(anyString(), any(ToolContext.class));
	}

	@Test
	void execute_mcp工具alwaysLoad_也拦截() {
		ToolExecutionResult result = execute("mcp__core__always");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("已加载到工具列表，请直接调用");
	}

	// ============ 隐藏工具委托执行 ============

	@Test
	void execute_隐藏工具_权限放行后委托成功() {
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isTrue();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.SUCCESS);
		assertThat(result.alreadyReported()).isTrue();
		assertThat(result.text()).isEqualTo("sent");
		verify(slackSendCb).call(anyString(), any(ToolContext.class));
	}

	@Test
	void execute_目标工具不存在_返回错误引导发现() {
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("NoSuchTool");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("不存在");
		assertThat(result.text()).contains("SearchExtraTools");
	}

	// ============ MCP 可用性细分 ============

	/** stub MCP server 状态：status() 返回 name→status，getStatus 返回对应状态。 */
	private void mockServerStatus(McpServerStatus... statuses) {
		Map<String, McpServerStatus> map = new HashMap<>();
		for (McpServerStatus st : statuses) {
			map.put(st.name(), st);
		}
		when(mcpClientManager.status()).thenReturn(map);
		for (McpServerStatus st : statuses) {
			when(mcpClientManager.getStatus(st.name())).thenReturn(Optional.of(st));
		}
	}

	@Test
	void execute_mcp工具所属server已断开_返回不可用提示() {
		mockServerStatus(new McpServerStatus("slack", McpConnectionStatus.FAILED, "connection refused", 0));
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("不可用");
		assertThat(result.text()).contains("slack");
		assertThat(result.text()).contains("连接失败");
		assertThat(result.text()).contains("connection refused");
		assertThat(result.text()).doesNotContain("不存在");
	}

	@Test
	void execute_mcp工具所属server需授权_返回不可用提示() {
		mockServerStatus(new McpServerStatus("slack", McpConnectionStatus.NEEDS_AUTH, null, 0));
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("不可用");
		assertThat(result.text()).contains("需授权");
	}

	@Test
	void execute_mcp工具所属server已连接但工具不存在_按工具不存在处理() {
		mockServerStatus(new McpServerStatus("slack", McpConnectionStatus.CONNECTED, null, 10));
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("不存在");
		assertThat(result.text()).doesNotContain("不可用");
	}

	@Test
	void execute_mcp工具server未注册_按工具不存在处理() {
		// status() 未 stub，mockito 对 Map 返回空 map → findServer 无候选 → 按不存在处理
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("不存在");
	}

	@Test
	void execute_mcp工具server匹配歧义_按工具不存在处理() {
		// server a 与 a__b 均命中 mcp__a__b__c 前缀，findServer 无法唯一判定 → 按不存在处理，不误报不可用
		mockServerStatus(new McpServerStatus("a", McpConnectionStatus.FAILED, null, 0),
				new McpServerStatus("a__b", McpConnectionStatus.FAILED, null, 0));
		when(toolCallbackProvider.getTools(any())).thenReturn(List.of());
		ToolExecutionResult result = execute("mcp__a__b__c");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.text()).contains("不存在");
		assertThat(result.text()).doesNotContain("不可用");
	}

	@Test
	void execute_权限门禁拒绝_白名单外工具中转被拦截返回PERMISSION_DENIED() {
		// 模拟受限子 Agent：目标工具不在白名单，onToolGate（编排层实现含白名单门禁）返回 Deny
		when(streamCallbacks.onToolGate(anyString(), anyString(), anyString(), any(), any(), any(Optional.class)))
			.thenReturn(ToolGateResult.deny("工具不在白名单", ToolResultCode.PERMISSION_DENIED.code()));
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.PERMISSION_DENIED);
		assertThat(result.text()).contains("权限拒绝");
		assertThat(result.text()).contains("不在白名单");
		verify(slackSendCb, never()).call(anyString(), any(ToolContext.class));
	}

	// ============ 必填参数校验 ============

	/** 含 required 的真实 MCP 工具 Schema（channel/text 必填） */
	private static final String SLACK_SEND_SCHEMA = """
			{"type":"object","properties":{"channel":{"type":"string"},"text":{"type":"string"}},"required":["channel","text"]}
			""";

	/** 为目标工具装配含 required 的 schema，使参数校验生效。 */
	private void mockSlackSchema() {
		when(slackSendCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("mcp__slack__send_message")
			.description("Send a message to a Slack channel")
			.inputSchema(SLACK_SEND_SCHEMA)
			.build());
	}

	@Test
	void execute_缺少必填参数_返回错误提示且不委托执行() {
		mockSlackSchema();
		// 仅传 text，缺 channel
		ToolExecutionResult result = executor.execute(
				new ExecuteExtraToolDecision.ExecuteTool("mcp__slack__send_message", Map.of("text", "hello")), ctx());
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("缺少必填参数");
		assertThat(result.text()).contains("channel");
		assertThat(result.text()).contains("SearchExtraTools");
		assertThat(result.text()).contains("select:");
		verify(slackSendCb, never()).call(anyString(), any(ToolContext.class));
	}

	@Test
	void execute_必填参数齐备_正常委托执行() {
		mockSlackSchema();
		ToolExecutionResult result = executor.execute(new ExecuteExtraToolDecision.ExecuteTool(
				"mcp__slack__send_message", Map.of("channel", "#general", "text", "hello")), ctx());
		assertThat(result.isSuccess()).isTrue();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.SUCCESS);
		assertThat(result.text()).isEqualTo("sent");
		verify(slackSendCb).call(anyString(), any(ToolContext.class));
	}

	@Test
	void execute_必填参数传null_视为缺失() {
		mockSlackSchema();
		Map<String, Object> params = new HashMap<>();
		params.put("channel", "#general");
		params.put("text", null);
		ToolExecutionResult result = executor
			.execute(new ExecuteExtraToolDecision.ExecuteTool("mcp__slack__send_message", params), ctx());
		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.text()).contains("text");
		verify(slackSendCb, never()).call(anyString(), any(ToolContext.class));
	}

	@Test
	void execute_schema无required字段_跳过校验正常执行() {
		when(slackSendCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("mcp__slack__send_message")
			.description("Send a message to a Slack channel")
			.inputSchema("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}")
			.build());
		ToolExecutionResult result = execute("mcp__slack__send_message");
		assertThat(result.isSuccess()).isTrue();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.SUCCESS);
		assertThat(result.text()).isEqualTo("sent");
		verify(slackSendCb).call(anyString(), any(ToolContext.class));
	}

}
