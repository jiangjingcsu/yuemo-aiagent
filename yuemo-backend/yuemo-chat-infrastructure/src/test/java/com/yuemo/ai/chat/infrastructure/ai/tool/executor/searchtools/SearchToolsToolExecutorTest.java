package com.yuemo.ai.chat.infrastructure.ai.tool.executor.searchtools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.searchextratools.SearchExtraToolsDecision;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;

/**
 * {@link SearchToolsToolExecutor} 工具发现 + 动态装载逻辑单元测试。
 * <p>
 * 覆盖三种查询模式 + P1 高级操作符，并额外验证<b>动态装载</b>核心行为：
 * </p>
 * <ul>
 * <li>发现的<b>未加载</b>（deferred）工具经 {@link StreamCallbacks#recordDynamicToolNames}
 * 记录为动态工具。</li>
 * <li>已加载（fixed）工具不触发 {@code recordDynamicToolNames}（已注入 tools 数组，直接调用）。</li>
 * <li>返回文本提示「已装载到工具列表 / 请直接调用」，且<b>不引导 ExecuteExtraTool 中转</b>。</li>
 * </ul>
 *
 * <p>
 * <b>与 SearchExtraTools 测试的差异</b>：SearchTools 发现后装载工具而非中转执行，故断言
 * {@code recordDynamicToolNames} 调用 + 直接调用提示，而非 ExecuteExtraTool 引导。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchToolsToolExecutorTest {

	@Mock
	private ToolRegistry toolRegistry;

	@Mock
	private ToolCallbackProvider toolCallbackProvider;

	@Mock
	private ToolCallback readCb;

	@Mock
	private ToolCallback writeCb;

	@Mock
	private ToolCallback slackSendCb;

	@Mock
	private ToolCallback slackReceiveCb;

	@Mock
	private ToolCallback sendMessageCb;

	@Mock
	private ToolCallback chatSendCb;

	@Mock
	private ToolCallRequest<?> toolCallRequest;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	/** 测试工具的最小 JSON Schema */
	private static final String MINIMAL_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

	/** 真实工具 Schema（含 properties 与 required），用于断言装载结果不下发 schema */
	private static final String SLACK_SEND_SCHEMA = """
			{"type":"object","properties":{"channel":{"type":"string","description":"目标频道名称或 ID，如 #general"},"text":{"type":"string","description":"要发送的文本内容"}},"required":["channel","text"]}
			""";

	private SearchToolsToolExecutor executor;

	@BeforeEach
	void setUp() {
		when(readCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("Read")
			.description("Read a file from the file system")
			.inputSchema(MINIMAL_SCHEMA)
			.build());
		when(writeCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("Write")
			.description("Write content to a file")
			.inputSchema(MINIMAL_SCHEMA)
			.build());
		when(slackSendCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("mcp__slack__send_message")
			.description("Send a message to a Slack channel")
			.inputSchema(SLACK_SEND_SCHEMA)
			.build());
		when(slackReceiveCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("mcp__slack__receive_message")
			.description("Receive messages from a Slack channel")
			.inputSchema(MINIMAL_SCHEMA)
			.build());
		when(sendMessageCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("SendMessage")
			.description("Send a chat message")
			.inputSchema(MINIMAL_SCHEMA)
			.build());
		when(chatSendCb.getToolDefinition()).thenReturn(ToolDefinition.builder()
			.name("mcp__chat__send_message")
			.description("Send a chat message via chat API")
			.inputSchema(MINIMAL_SCHEMA)
			.build());

		when(toolRegistry.allToolNames()).thenReturn(Set.of("Read", "Write", "mcp__slack__send_message",
				"mcp__slack__receive_message", "SendMessage", "mcp__chat__send_message"));
		when(toolCallbackProvider.getTools(any()))
			.thenReturn(List.of(readCb, writeCb, slackSendCb, slackReceiveCb, sendMessageCb, chatSendCb));

		// 已加载工具（内置核心工具）经 isLoadedTool 判定已注入 tools 数组，直接调用、不装载；
		// MCP 工具未 stub，默认 false（隐藏未加载，需动态装载）
		when(streamCallbacks.isLoadedTool("Read")).thenReturn(true);
		when(streamCallbacks.isLoadedTool("Write")).thenReturn(true);
		when(streamCallbacks.isLoadedTool("SendMessage")).thenReturn(true);

		// 当前会话白名单默认全量放行
		when(streamCallbacks.isAllowedTool(anyString())).thenReturn(true);

		executor = new SearchToolsToolExecutor(toolRegistry, toolCallbackProvider);
	}

	/** 构造执行上下文。 */
	private ToolExecutionContext ctx() {
		return new ToolExecutionContext(toolCallRequest, toolConfigPort, streamCallbacks);
	}

	/** 执行一次工具发现并返回结果文本。 */
	private String execute(String query) {
		ToolExecutionResult result = executor.execute(new SearchExtraToolsDecision.SearchTools(query), ctx());
		assertThat(result.isSuccess()).isTrue();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.SUCCESS);
		return result.text();
	}

	// ============ select: 精确选择 + 动态装载 ============

	@Test
	void select_发现未加载工具后动态装载() {
		String text = execute("select:mcp__slack__send_message");
		assertThat(text).contains("已找到 1 个工具，并已装载到工具列表: mcp__slack__send_message");
		assertThat(text).contains("请直接调用");
		assertThat(text).doesNotContain("ExecuteExtraTool");
		// 装载后 tools 数组自带完整 schema，message 不重复下发（与 HIDDEN 的 select 返回 schema 本质差异）
		assertThat(text).doesNotContain("--- mcp__slack__send_message ---");
		assertThat(text).doesNotContain("输入参数 Schema:");
		assertThat(text).doesNotContain("描述:");
		verify(streamCallbacks).recordDynamicToolNames(Set.of("mcp__slack__send_message"));
	}

	@Test
	void select_已加载工具不触发动态装载() {
		String text = execute("select:Read,Write");
		assertThat(text).contains("已找到 2 个已加载工具: Read, Write");
		assertThat(text).contains("请直接调用");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	@Test
	void select_混合已加载与未加载_仅装载未加载() {
		String text = execute("select:Read,mcp__slack__send_message");
		assertThat(text).contains("已找到 1 个已加载工具: Read");
		assertThat(text).contains("已找到 1 个工具，并已装载到工具列表: mcp__slack__send_message");
		verify(streamCallbacks).recordDynamicToolNames(Set.of("mcp__slack__send_message"));
	}

	@Test
	void select_工具名大小写不匹配时提示missing_不装载() {
		String text = execute("select:read");
		assertThat(text).contains("以下工具不存在: read");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	@Test
	void select_全部不存在时给出引导_不装载() {
		String text = execute("select:Nope,AlsoNope");
		assertThat(text).contains("未找到任何已注册的工具");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	// ============ 裸工具名 fast-path ============

	@Test
	void fastPath_已加载工具精确命中提示直接调用_不装载() {
		String text = execute("Read");
		assertThat(text).contains("已找到 1 个已加载工具: Read");
		assertThat(text).contains("请直接调用");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	@Test
	void fastPath_未加载工具精确命中并装载() {
		String text = execute("mcp__slack__send_message");
		assertThat(text).contains("已找到 1 个工具，并已装载到工具列表: mcp__slack__send_message");
		assertThat(text).contains("请直接调用");
		assertThat(text).doesNotContain("ExecuteExtraTool");
		verify(streamCallbacks).recordDynamicToolNames(Set.of("mcp__slack__send_message"));
	}

	// ============ 关键词打分搜索 ============

	@Test
	void keyword_无操作符按名称匹配并装载() {
		String text = execute("slack");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__slack__receive_message");
		assertThat(text).doesNotContain("Read");
		assertThat(text).contains("已装载到工具列表");
		assertThat(text).contains("请直接调用");
		// 命中的两个未加载工具均被装载
		verify(streamCallbacks)
			.recordDynamicToolNames(Set.of("mcp__slack__send_message", "mcp__slack__receive_message"));
	}

	@Test
	void keyword_无匹配时返回引导提示_不装载() {
		String text = execute("zzzz");
		assertThat(text).contains("未找到");
		assertThat(text).contains("select:");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	@Test
	void operator_required_AND过滤仅保留命中项并装载() {
		String text = execute("+slack");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__slack__receive_message");
		assertThat(text).doesNotContain("Read");
		assertThat(text).doesNotContain("SendMessage");
		verify(streamCallbacks)
			.recordDynamicToolNames(Set.of("mcp__slack__send_message", "mcp__slack__receive_message"));
	}

	@Test
	void operator_excluded_NOT过滤剔除命中项() {
		String text = execute("+slack -receive");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).doesNotContain("mcp__slack__receive_message");
		verify(streamCallbacks).recordDynamicToolNames(Set.of("mcp__slack__send_message"));
	}

	@Test
	void operator_required不满足时无结果_不装载() {
		String text = execute("+slack +github");
		assertThat(text).contains("未找到");
		verify(streamCallbacks, never()).recordDynamicToolNames(any());
	}

	// ============ 白名单过滤（受限子 Agent） ============

	@Test
	void 受限白名单_select白名单外工具视为不存在_不装载() {
		when(streamCallbacks.isAllowedTool("Read")).thenReturn(false);
		String text = execute("select:Read,mcp__slack__send_message");
		assertThat(text).contains("以下工具不存在: Read");
		assertThat(text).contains("已找到 1 个工具，并已装载到工具列表: mcp__slack__send_message");
		verify(streamCallbacks).recordDynamicToolNames(Set.of("mcp__slack__send_message"));
	}

	@Test
	void 受限白名单_keywordSearch白名单外工具不出现在结果() {
		when(streamCallbacks.isAllowedTool("Write")).thenReturn(false);
		when(streamCallbacks.isAllowedTool("SendMessage")).thenReturn(false);
		String text = execute("send");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__chat__send_message");
		assertThat(text).doesNotContain("SendMessage");
		assertThat(text).doesNotContain("Write");
	}

}