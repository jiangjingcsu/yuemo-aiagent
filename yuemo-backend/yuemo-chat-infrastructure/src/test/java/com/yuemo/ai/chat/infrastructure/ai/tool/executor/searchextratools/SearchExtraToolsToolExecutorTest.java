package com.yuemo.ai.chat.infrastructure.ai.tool.executor.searchextratools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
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
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;

/**
 * {@link SearchExtraToolsToolExecutor} 工具发现逻辑单元测试。
 * <p>
 * 覆盖三种查询模式 + P1 高级操作符：
 * </p>
 * <ul>
 * <li>{@code select:} 前缀（大小写不敏感识别 + 工具名 trim + 逗号多选 + 选定即返回完整 schema + missing 提示）。</li>
 * <li>裸工具名 fast-path 精确命中（等同 select: 单名，含 schema 下发）。</li>
 * <li>关键词打分搜索（无操作符，回归保护；仅名字 + 简短描述，引导 select: 取参数结构）。</li>
 * <li>操作符 {@code +term}（required AND 过滤）与 {@code -term}（excluded NOT 过滤）。</li>
 * <li>无匹配时返回引导提示（resultCode=SUCCESS，文本提示）。</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：mock {@link ToolCallbackProvider}（getTools 返回内置 + MCP 模拟工具）与
 * {@link StreamCallbacks}（resolveAllowedToolNames 返回会话允许集、isLoadedTool 判定工具是否已注入 tools
 * 数组——内置核心工具 Read/Write/SendMessage 为已加载，MCP 工具为隐藏未加载），直接构造
 * {@link SearchExtraToolsDecision.SearchTools} 调 {@code execute}。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchExtraToolsToolExecutorTest {

	/** 默认会话允许集（白名单工具全集，主 Agent 场景全量放行） */
	private static final Set<String> ALL_ALLOWED = Set.of("Read", "Write", "mcp__slack__send_message",
			"mcp__slack__receive_message", "SendMessage", "mcp__chat__send_message");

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

	/**
	 * 测试工具的最小 JSON Schema（executor 仅读取 name/description，schema 只需非空以满足 ToolDefinition
	 * 构建校验）
	 */
	private static final String MINIMAL_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

	/** 供 discover 断言使用的真实工具 Schema（含 properties 与 required） */
	private static final String SLACK_SEND_SCHEMA = """
			{"type":"object","properties":{"channel":{"type":"string","description":"目标频道名称或 ID，如 #general"},"text":{"type":"string","description":"要发送的文本内容"}},"required":["channel","text"]}
			""";

	private SearchExtraToolsToolExecutor executor;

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

		// 模拟 YuemoToolRegistryImpl.getTools：按传入的名字集合过滤回调（白名单外工具不返回），
		// 与生产实现口径一致——executor 不再自行 isAllowedTool 过滤，语料即允许集
		when(toolCallbackProvider.getTools(any())).thenAnswer(inv -> {
			Set<String> allowed = inv.getArgument(0);
			return List.of(readCb, writeCb, slackSendCb, slackReceiveCb, sendMessageCb, chatSendCb)
				.stream()
				.filter(cb -> allowed.contains(cb.getToolDefinition().name()))
				.toList();
		});

		// 当前会话允许集默认全量放行（主 Agent 场景）；受限子 Agent 白名单在专门用例中单独 stub
		// resolveAllowedToolNames 覆盖（白名单本身就是允许工具全集，替代原注册表 ∩ isAllowedTool 过滤）
		when(streamCallbacks.resolveAllowedToolNames()).thenReturn(ALL_ALLOWED);

		// 已加载工具（内置核心工具）经 isLoadedTool 判定为已注入 tools 数组，搜索结果中直接排除/提示直接调用；
		// MCP 工具未 stub，默认 false（隐藏未加载，需经 SearchExtraTools 发现 + ExecuteExtraTool 中转）
		when(streamCallbacks.isLoadedTool("Read")).thenReturn(true);
		when(streamCallbacks.isLoadedTool("Write")).thenReturn(true);
		when(streamCallbacks.isLoadedTool("SendMessage")).thenReturn(true);

		executor = new SearchExtraToolsToolExecutor(toolCallbackProvider);
	}

	/** 构造执行上下文（SearchExtraTools 仅用 callbacks.isLoadedTool 判断工具是否已加载）。 */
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

	// ============ select: 精确选择 + 完整 schema ============

	@Test
	void select_前缀大小写不敏感且工具名trim() {
		String text = execute("Select: Read , mcp__slack__send_message  ");
		assertThat(text).contains("已加载工具可直接调用，无需查询参数结构: Read");
		assertThat(text).contains("已找到 1 个工具的完整信息");
		assertThat(text).contains("--- mcp__slack__send_message ---");
		assertThat(text).contains("输入参数 Schema:");
	}

	@Test
	void select_单个隐藏工具返回完整schema() {
		String text = execute("select:mcp__slack__send_message");
		assertThat(text).contains("已找到 1 个工具的完整信息");
		assertThat(text).contains("--- mcp__slack__send_message ---");
		assertThat(text).contains("描述: Send a message to a Slack channel");
		assertThat(text).contains("输入参数 Schema:");
		assertThat(text).contains("\"channel\"");
		assertThat(text).contains("\"text\"");
		assertThat(text).contains("required");
		assertThat(text).contains("ExecuteExtraTool");
	}

	@Test
	void select_已加载工具提示直接调用不下发schema() {
		String text = execute("select:Read,Write");
		assertThat(text).contains("已加载工具可直接调用，无需查询参数结构: Read, Write");
		assertThat(text).doesNotContain("输入参数 Schema:");
		assertThat(text).doesNotContain("请使用 ExecuteExtraTool 调用");
	}

	@Test
	void select_工具名大小写敏感不匹配时提示missing() {
		String text = execute("select:read");
		assertThat(text).contains("以下工具不存在: read");
		assertThat(text).contains("select:");
	}

	@Test
	void select_部分工具不存在时提示missing且存在者下发schema() {
		String text = execute("select:mcp__slack__send_message,Nope");
		assertThat(text).contains("以下工具不存在: Nope");
		assertThat(text).contains("输入参数 Schema:");
	}

	@Test
	void select_全部不存在时给出引导() {
		String text = execute("select:Nope,AlsoNope");
		assertThat(text).contains("未找到任何已注册的工具");
		assertThat(text).contains("AlsoNope");
	}

	// ============ 裸工具名 fast-path（等同 select: 单名） ============

	@Test
	void fastPath_已加载工具精确命中提示直接调用() {
		String text = execute("Read");
		assertThat(text).contains("已加载工具可直接调用，无需查询参数结构: Read");
		assertThat(text).doesNotContain("输入参数 Schema:");
	}

	@Test
	void fastPath_隐藏工具精确命中下发schema并引导中转() {
		String text = execute("mcp__slack__send_message");
		assertThat(text).contains("已找到 1 个工具的完整信息");
		assertThat(text).contains("--- mcp__slack__send_message ---");
		assertThat(text).contains("输入参数 Schema:");
		assertThat(text).contains("请使用 ExecuteExtraTool 调用");
	}

	// ============ 关键词打分搜索（无操作符，回归） ============

	@Test
	void keyword_无操作符按名称匹配() {
		String text = execute("slack");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__slack__receive_message");
		assertThat(text).doesNotContain("Read");
		// 衔接引导：候选仅含名字+简短描述，确定后经 select: 取参数结构
		assertThat(text).contains("select:");
		assertThat(text).contains("获取完整参数结构");
	}

	@Test
	void keyword_无匹配时返回引导提示() {
		String text = execute("zzzz");
		assertThat(text).contains("未找到");
		assertThat(text).contains("select:");
	}

	// ============ 高级操作符 ============

	@Test
	void operator_required_AND过滤仅保留命中项() {
		// +slack 必须命中：仅两个 slack 工具留下
		String text = execute("+slack");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__slack__receive_message");
		assertThat(text).doesNotContain("Read");
		assertThat(text).doesNotContain("SendMessage");
	}

	@Test
	void operator_excluded_NOT过滤剔除命中项() {
		// +slack 必须命中且 -receive 排除：仅剩 send_message
		String text = execute("+slack -receive");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).doesNotContain("mcp__slack__receive_message");
	}

	@Test
	void operator_required加optional打分_已加载工具排除未加载工具保留() {
		// +send 必须命中：mcp__slack__send_message 与 mcp__chat__send_message 两个未加载工具命中并保留；
		// SendMessage/Read/Write 已加载（fixed）被排除出搜索结果
		String text = execute("+send -receive");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__chat__send_message");
		assertThat(text).doesNotContain("SendMessage");
		assertThat(text).doesNotContain("mcp__slack__receive_message");
		assertThat(text).doesNotContain("Read");
		assertThat(text).doesNotContain("Write");
	}

	@Test
	void operator_required不满足时无结果() {
		String text = execute("+slack +github");
		assertThat(text).contains("未找到");
	}

	// ============ 白名单过滤（受限子 Agent，白名单外工具不可发现） ============

	@Test
	void 受限白名单_select白名单外工具视为不存在() {
		// 模拟受限子 Agent：Read 不在其白名单（允许集不含 Read）
		when(streamCallbacks.resolveAllowedToolNames()).thenReturn(Set.of("Write", "mcp__slack__send_message",
				"mcp__slack__receive_message", "SendMessage", "mcp__chat__send_message"));
		String text = execute("select:Read,mcp__slack__send_message");
		assertThat(text).contains("以下工具不存在: Read");
		assertThat(text).contains("已找到 1 个工具的完整信息");
		assertThat(text).doesNotContain("无需查询参数结构: Read");
	}

	@Test
	void 受限白名单_fastPath白名单外工具不命中_落入关键词搜索且被过滤() {
		when(streamCallbacks.resolveAllowedToolNames()).thenReturn(
				Set.of("Read", "Write", "mcp__slack__receive_message", "SendMessage", "mcp__chat__send_message"));
		String text = execute("mcp__slack__send_message");
		// fast-path 不命中（白名单外，allowed 不含该名），落入关键词搜索；白名单外的
		// mcp__slack__send_message 被过滤、绝不出现于结果（query 分词可能命中其他白名单内工具的 token 词，
		// 故结果为关键词搜索格式而非"未找到"引导）
		assertThat(text).contains("匹配工具");
		assertThat(text).doesNotContain("mcp__slack__send_message");
	}

	@Test
	void 受限白名单_keywordSearch白名单外工具不出现在结果() {
		// 受限子 Agent：Write/SendMessage 白名单外；关键字 send 仅命中白名单内的 slack/chat send
		when(streamCallbacks.resolveAllowedToolNames()).thenReturn(
				Set.of("Read", "mcp__slack__send_message", "mcp__slack__receive_message", "mcp__chat__send_message"));
		String text = execute("send");
		assertThat(text).contains("mcp__slack__send_message");
		assertThat(text).contains("mcp__chat__send_message");
		assertThat(text).doesNotContain("SendMessage");
		assertThat(text).doesNotContain("Write");
	}

}
