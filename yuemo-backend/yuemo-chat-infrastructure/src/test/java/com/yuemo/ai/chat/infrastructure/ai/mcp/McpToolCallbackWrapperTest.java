package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.yuemo.ai.chat.domain.constants.ToolContextKeys;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolFileContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.infrastructure.ai.chat.gateway.AdvisorConstants;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link McpToolCallbackWrapper} 单元测试。
 *
 * <p>
 * 覆盖 spec 中 P0 级检查点「单元测试覆盖大文本截断、image/resource 转换、失败场景」。 通过 mock
 * {@link McpSyncClient}（直接 mock callTool 返回 {@link CallToolResult}）+ 真实 {@link ToolOutputStore}（含 mock
 * {@link ToolConfigPort}） 的组合，验证包装器对 result.content() 的分类处理、大文本截断、结构化输出构造与事件上报行为。
 * </p>
 *
 * <p>
 * 测试用例覆盖：
 * </p>
 * <ul>
 * <li>getToolDefinition 由 McpToolUtils 构造（含 prefixedToolName）</li>
 * <li>纯文本内容成功路径（事件上报 + structured 字段）</li>
 * <li>大文本截断（超阈值时构造外置文件 + 双端预览）</li>
 * <li>ImageContent 转 ToolFileContent 附件（base64 解码 + 文件落盘）</li>
 * <li>AudioContent 独立处理（SDK 已正确反序列化，不再降级为 Image）</li>
 * <li>EmbeddedResource 处理（URI/mimeType 记录 + TextResourceContents.text 提取）</li>
 * <li>失败场景：mcpClient.callTool 抛异常时构造 ErrorInfo + 上报 ToolFailed</li>
 * <li>失败场景：isError=true 时构造 ErrorInfo + 上报 ToolFailed</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["setUp: 构造 wrapper(mcpClient, tool, store, mapper)"] --> B["构造 ToolContext(toolCallId/callbacks/workspace)"]
 *     B --> C["mock mcpClient.callTool 返回 CallToolResult"]
 *     C --> D["wrapper.call(toolInput, ctx)"]
 *     D --> E["验证: 返回文本/事件上报/structured 字段"]
 * ```
 * @formatter:on
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class McpToolCallbackWrapperTest {

	/** 测试用 MCP server 名 */
	private static final String SERVER_NAME = "test-server";

	/** 测试用 MCP 工具名 */
	private static final String TOOL_NAME = "search";

	/** 测试用 prefixedToolName */
	private static final String PREFIXED_TOOL_NAME = "mcp__" + SERVER_NAME + "__" + TOOL_NAME;

	/** 测试用 toolCallId */
	private static final String TOOL_CALL_ID = "call_test_001";

	@TempDir
	private Path tempCwd;

	@Mock
	private McpSyncClient mcpClient;

	@Mock
	private StreamCallbacks callbacks;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private ToolConfigPort.Common commonConfig;

	@Mock
	private Tool mcpTool;

	@Mock
	private SessionPathCache sessionPathCache;

	/** 测试用 ObjectMapper（与生产环境等价的 Jackson 3.x + 注册 McpToolOutput 子类型） */
	private ObjectMapper objectMapper;

	/** 被测对象 */
	private McpToolCallbackWrapper wrapper;

	@BeforeEach
	void setUp() {
		// 构造真实 Workspace（@TempDir 注入的临时目录作为 cwd，避免 mock final class 的复杂度）
		Workspace workspace = Workspace.create("test-ws", tempCwd);

		// 构造测试用 ObjectMapper：注册 McpToolOutput 子类型，保证 serializeStructured 正常工作
		SimpleModule module = new SimpleModule("TestToolOutputSubtypes");
		module.registerSubtypes(McpToolOutput.class);
		objectMapper = JsonMapper.builder().addModule(module).build();

		// 构造真实 ToolOutputStore（mock ToolConfigPort 提供截断阈值）
		ToolOutputStore toolOutputStore = new ToolOutputStore(toolConfigPort, objectMapper, sessionPathCache);

		// mock McpSchema.Tool：仅 name() 被包装器读取（用于 McpToolOutput.originalName）
		when(mcpTool.name()).thenReturn(TOOL_NAME);

		// 默认 mock：common 配置返回较大阈值（不触发截断），单测可按需覆盖
		when(commonConfig.maxOutputLength()).thenReturn(10000);
		when(toolConfigPort.common()).thenReturn(commonConfig);

		wrapper = new McpToolCallbackWrapper(mcpClient, mcpTool, SERVER_NAME, PREFIXED_TOOL_NAME, toolOutputStore,
				objectMapper, sessionPathCache);

		// workspace 经 callbacks 端口查询（不再经 ToolContext Map 注入），mock currentWorkspace 返回真实实例
		when(callbacks.currentWorkspace()).thenReturn(workspace);
		// 会话 ID 经 callbacks 端口查询（定位 per-session 工具输出目录），mock 返回固定值
		when(callbacks.currentSessionId()).thenReturn(SessionId.create());
	}

	/**
	 * 构造 ToolContext（注入 toolCallId / callbacks）。
	 * @return 含必要 key 的 ToolContext
	 */
	private ToolContext buildToolContext() {
		Map<String, Object> ctx = new HashMap<>();
		ctx.put(ToolContextKeys.TOOL_CALL_ID_KEY, TOOL_CALL_ID);
		ctx.put(AdvisorConstants.CTX_STREAM_CALLBACKS, callbacks);
		return new ToolContext(ctx);
	}

	/**
	 * 构造成功的 {@link CallToolResult}（isError=false）。
	 * @param contents MCP content 列表
	 * @return CallToolResult 实例
	 */
	private CallToolResult callToolResult(List<McpSchema.Content> contents) {
		return new CallToolResult(contents, false, null, null);
	}

	// ============ getToolDefinition ============

	@Test
	@DisplayName("getToolDefinition 由 McpToolUtils 构造，name 为 prefixedToolName")
	void getToolDefinition_由McpToolUtils构造() {
		ToolDefinition def = wrapper.getToolDefinition();

		assertThat(def.name()).isEqualTo(PREFIXED_TOOL_NAME);
	}

	// ============ 纯文本成功路径 ============

	@Test
	@DisplayName("纯文本内容：上报 ToolSuccess 事件，返回拼接文本，structured 为 McpToolOutput")
	void call_纯文本_上报Success并返回文本() {
		// given：mcpClient.callTool 返回两段文本
		List<McpSchema.Content> contents = List.of(new McpSchema.TextContent("hello world"),
				new McpSchema.TextContent("second line"));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回文本为两段拼接（换行分隔）
		assertThat(result).isEqualTo("hello world\nsecond line");

		// then：上报 ToolSuccess 事件，structured 为 McpToolOutput
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		assertThat(toolResult.structured()).isInstanceOf(McpToolOutput.class);
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.serverName()).isEqualTo(SERVER_NAME);
		assertThat(mcpOutput.originalName()).isEqualTo(TOOL_NAME);
		assertThat(mcpOutput.contentSummary()).contains("texts=2").contains("images=0").contains("resources=0");
		// outputPaths 不在 structured 里（与内置 ToolOutput 子类一致），从 ToolResult 顶层读取
		assertThat(toolResult.outputPaths()).isEmpty();
		// content 中应含两段文本
		assertThat(toolResult.content()).hasSize(2);
		assertThat(((ToolTextContent) toolResult.content().get(0)).text()).isEqualTo("hello world");

		// then：未上报 ToolFailed
		verify(callbacks, never()).onToolFail(any());
	}

	// ============ 大文本截断 ============

	@Test
	@DisplayName("大文本超阈值：外置到文件，返回预览+marker，outputPaths 非空")
	void call_大文本超阈值_外置到文件并返回预览() {
		// given：把截断阈值调小到 100 字符
		when(commonConfig.maxOutputLength()).thenReturn(100);

		// 构造一段 500 字符的文本（超过 100 阈值）
		String largeText = "A".repeat(500);
		List<McpSchema.Content> contents = List.of(new McpSchema.TextContent(largeText));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回文本含 marker（指向外置文件）
		assertThat(result).contains("输出已截断").contains("完整内容已保存至");

		// then：上报 ToolSuccess，outputPaths 非空（外置文件已落盘）
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		assertThat(toolResult.structured()).isInstanceOf(McpToolOutput.class);
		// outputPaths 从 ToolResult 顶层读取（不在 structured 里）
		assertThat(toolResult.outputPaths()).hasSize(1);
		assertThat(toolResult.outputPaths().get(0)).contains("tool_");

		// then：外置文件确实存在且内容完整
		Path outputFile = Path.of(toolResult.outputPaths().get(0));
		assertThat(Files.exists(outputFile)).isTrue();
		assertThat(Files.isRegularFile(outputFile)).isTrue();
	}

	// ============ ImageContent 转 ToolFileContent ============

	@Test
	@DisplayName("ImageContent：base64 解码后落盘为文件，构造 ToolFileContent 附件")
	void call_imageContent_转ToolFileContent() throws IOException {
		// given：构造 1x1 PNG 的 base64 数据
		String pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
		List<McpSchema.Content> contents = List.of(new McpSchema.ImageContent(null, pngBase64, "image/png"));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回空字符串（ToolFileContent 不参与 LLM 文本拼接）
		assertThat(result).isEmpty();

		// then：上报 ToolSuccess，content 含 ToolFileContent
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.contentSummary()).contains("images=1").contains("texts=0");

		// content 中应含 ToolFileContent（图片附件）
		List<ToolContent> contentList = new ArrayList<>(toolResult.content());
		ToolFileContent fileContent = (ToolFileContent) contentList.stream()
			.filter(c -> c instanceof ToolFileContent)
			.findFirst()
			.orElseThrow(() -> new AssertionError("应含 ToolFileContent"));
		assertThat(fileContent.name()).startsWith("mcp_image_");
		assertThat(fileContent.name()).endsWith(".png");
		// source 指向落盘文件的绝对路径（WorkspaceLayout.toolOutputDir 解析到
		// ~/.yuemoagent/projects/<sanitized-cwd>/tool-output/ 下）
		assertThat(fileContent.source()).contains("tool-output");

		// then：图片文件确实存在
		Path imageFile = Path.of(fileContent.source());
		assertThat(Files.exists(imageFile)).isTrue();
		assertThat(Files.isRegularFile(imageFile)).isTrue();
		assertThat(Files.size(imageFile)).isGreaterThan(0L);
	}

	// ============ EmbeddedResource 处理 ============

	@Test
	@DisplayName("EmbeddedResource：URI/mimeType 记录到 summary，TextResourceContents.text 加入 rawContent")
	void call_embeddedResource_记录URI并提取文本() {
		// given：构造一个 TextResourceContents（带 uri/mimeType/text）
		TextResourceContents resource = new TextResourceContents("file:///test/resource.txt", "text/plain",
				"resource body content");
		List<McpSchema.Content> contents = List.of(new McpSchema.EmbeddedResource(null, resource));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回文本为 resource 的 text 字段
		assertThat(result).isEqualTo("resource body content");

		// then：上报 ToolSuccess，summary 含 URI
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.contentSummary()).contains("resources=1").contains("file:///test/resource.txt");
	}

	// ============ 失败场景 ============

	@Test
	@DisplayName("mcpClient.callTool 抛异常：构造 ErrorInfo 并上报 ToolFailed")
	void call_callTool抛异常_上报ToolFailed() {
		// given：mcpClient.callTool 抛异常（模拟 MCP server 执行失败）
		when(mcpClient.callTool(any(CallToolRequest.class)))
			.thenThrow(new IllegalStateException("Error calling tool: [TextContent[Some error data]]"));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回异常原文给 LLM
		assertThat(result).contains("Error calling tool");

		// then：上报 ToolFailed，error.code 为 EXECUTION_FAILED
		ArgumentCaptor<ToolFailContext> failCtxCaptor = ArgumentCaptor.forClass(ToolFailContext.class);
		verify(callbacks).onToolFail(failCtxCaptor.capture());

		ErrorInfo error = failCtxCaptor.getValue().error();
		assertThat(error.code()).isEqualTo(ToolResultCode.EXECUTION_FAILED.code());
		assertThat(error.retryable()).isEqualTo(ToolResultCode.EXECUTION_FAILED.retryable());
		assertThat(error.message()).contains("Error calling tool");

		// then：未上报 ToolSuccess
		verify(callbacks, never()).onToolSuccess(any());
	}

	@Test
	@DisplayName("mcpClient.callTool 抛通用异常：构造 ErrorInfo 并上报 ToolFailed")
	void call_callTool抛通用异常_上报ToolFailed() {
		// given：mcpClient.callTool 抛 RuntimeException（模拟网络异常等未识别失败）
		when(mcpClient.callTool(any(CallToolRequest.class))).thenThrow(new RuntimeException("network timeout"));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回异常原文给 LLM
		assertThat(result).isEqualTo("network timeout");

		// then：上报 ToolFailed，error.code 为 EXECUTION_FAILED
		ArgumentCaptor<ToolFailContext> failCtxCaptor = ArgumentCaptor.forClass(ToolFailContext.class);
		verify(callbacks).onToolFail(failCtxCaptor.capture());

		ErrorInfo error = failCtxCaptor.getValue().error();
		assertThat(error.code()).isEqualTo(ToolResultCode.EXECUTION_FAILED.code());
		assertThat(error.message()).isEqualTo("network timeout");

		// then：未上报 ToolSuccess
		verify(callbacks, never()).onToolSuccess(any());
	}

	// ============ 混合内容（综合场景） ============

	@Test
	@DisplayName("混合内容：text + image + resource 同时存在，summary 准确统计")
	void call_混合内容_summary准确统计() {
		// given：构造混合内容（1 text + 1 image + 1 resource）
		TextResourceContents resource = new TextResourceContents("file:///mixed/res.txt", "text/plain", "res text");
		List<McpSchema.Content> contents = List.of(new McpSchema.TextContent("text content"),
				new McpSchema.ImageContent(null, "iVBORw0KGgo=", "image/png"),
				new McpSchema.EmbeddedResource(null, resource));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回文本为 text content + res text（image 不参与拼接）
		assertThat(result).isEqualTo("text content\nres text");

		// then：summary 准确统计
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.contentSummary()).contains("contents=3")
			.contains("texts=1")
			.contains("images=1")
			.contains("resources=1")
			.contains("file:///mixed/res.txt");
	}

	// ============ 空内容兜底 ============

	@Test
	@DisplayName("空 content 列表：用 structured JSON 兜底为 LLM 文本，summary 含 contents=0")
	void call_空content_structured兜底为JSON文本() {
		// given：mcpClient.callTool 返回空 content 列表
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(List.of()));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：content 为空时 ToolOutputStore 用 structured JSON 兜底为 ToolTextContent，
		// 返回文本为 McpToolOutput 序列化后的 JSON（含 serverName/originalName/contentSummary 字段）
		assertThat(result).contains(SERVER_NAME).contains(TOOL_NAME).contains("contents=0");

		// then：上报 ToolSuccess，structured 为 McpToolOutput
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		assertThat(toolResult.structured()).isInstanceOf(McpToolOutput.class);
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.contentSummary()).contains("contents=0");
	}

	// ============ toolCategory: MCP annotations 映射 ============

	/**
	 * 构造测试用 {@link ToolAnnotations},仅填充参与映射的三个 hint 字段
	 * （{@code title}/{@code idempotentHint}/{@code returnDirect} 留 null,不影响映射结果）。
	 * @param readOnlyHint 只读 hint
	 * @param destructiveHint 破坏性 hint
	 * @param openWorldHint 开放世界 hint
	 * @return ToolAnnotations 实例
	 */
	private static ToolAnnotations ann(Boolean readOnlyHint, Boolean destructiveHint, Boolean openWorldHint) {
		return new ToolAnnotations(null, readOnlyHint, destructiveHint, null, openWorldHint, null);
	}

	@Test
	@DisplayName("annotations.readOnlyHint=true：映射到 READ_ONLY")
	void toolCategory_readOnlyHint为true_返回READ_ONLY() {
		when(mcpTool.annotations()).thenReturn(ann(true, null, null));

		assertThat(wrapper.toolCategory()).isEqualTo(ToolCategory.READ_ONLY);
	}

	@Test
	@DisplayName("annotations.destructiveHint=true：映射到 MUTATE_FILE")
	void toolCategory_destructiveHint为true_返回MUTATE_FILE() {
		when(mcpTool.annotations()).thenReturn(ann(null, true, null));

		assertThat(wrapper.toolCategory()).isEqualTo(ToolCategory.MUTATE_FILE);
	}

	@Test
	@DisplayName("annotations.openWorldHint=true（且无前两者）：映射到 NETWORK")
	void toolCategory_openWorldHint为true且无前两者_返回NETWORK() {
		when(mcpTool.annotations()).thenReturn(ann(null, null, true));

		assertThat(wrapper.toolCategory()).isEqualTo(ToolCategory.NETWORK);
	}

	@Test
	@DisplayName("annotations 所有 hint 均未声明（全 null）：返回 null（走未识别列）")
	void toolCategory_所有hint均未声明_返回null() {
		when(mcpTool.annotations()).thenReturn(ann(null, null, null));

		assertThat(wrapper.toolCategory()).isNull();
	}

	@Test
	@DisplayName("annotations 为 null：返回 null（走未识别列）")
	void toolCategory_annotations为null_返回null() {
		when(mcpTool.annotations()).thenReturn(null);

		assertThat(wrapper.toolCategory()).isNull();
	}

	@Test
	@DisplayName("destructiveHint 与 readOnlyHint 同时为 true：破坏性优先,返回 MUTATE_FILE")
	void toolCategory_destructive优先于readOnly_返回MUTATE_FILE() {
		// 同时声明 readOnlyHint=true 与 destructiveHint=true,按"更安全"原则取破坏性
		when(mcpTool.annotations()).thenReturn(ann(true, true, null));

		assertThat(wrapper.toolCategory()).isEqualTo(ToolCategory.MUTATE_FILE);
	}

	// ============ AudioContent 处理（Task 4） ============

	@Test
	@DisplayName("AudioContent：当作 Image 落盘为文件，构造 ToolFileContent 附件，summary 含 audios=1")
	void call_audioContent_转ToolFileContent() throws IOException {
		// given：构造 4 字节 PCM 头的 base64 数据，直接构造 AudioContent（SDK 已正确反序列化，
		// 不再走 JSON 注入模拟）
		String audioBase64 = Base64.getEncoder().encodeToString(new byte[] { 0x52, 0x49, 0x46, 0x46 });
		List<McpSchema.Content> contents = List.of(new McpSchema.AudioContent(null, audioBase64, "audio/wav"));
		when(mcpClient.callTool(any(CallToolRequest.class))).thenReturn(callToolResult(contents));

		// when
		String result = wrapper.call("{}", buildToolContext());

		// then：返回空字符串（ToolFileContent 不参与 LLM 文本拼接）
		assertThat(result).isEmpty();

		// then：上报 ToolSuccess，summary 含 audios=1（独立统计），images=0/texts=0
		ArgumentCaptor<ToolSuccessContext> ctxCaptor = ArgumentCaptor.forClass(ToolSuccessContext.class);
		verify(callbacks).onToolSuccess(ctxCaptor.capture());

		ToolResult toolResult = ctxCaptor.getValue().result();
		McpToolOutput mcpOutput = (McpToolOutput) toolResult.structured();
		assertThat(mcpOutput.contentSummary()).contains("audios=1").contains("images=0").contains("texts=0");

		// content 中应含 ToolFileContent（音频附件，文件名前缀 mcp_audio_，扩展名 .wav）
		List<ToolContent> contentList = new ArrayList<>(toolResult.content());
		ToolFileContent fileContent = (ToolFileContent) contentList.stream()
			.filter(c -> c instanceof ToolFileContent)
			.findFirst()
			.orElseThrow(() -> new AssertionError("应含 ToolFileContent"));
		assertThat(fileContent.name()).startsWith("mcp_audio_");
		assertThat(fileContent.name()).endsWith(".wav");
		assertThat(fileContent.source()).contains("tool-output");

		// then：音频文件确实存在且非空
		Path audioFile = Path.of(fileContent.source());
		assertThat(Files.exists(audioFile)).isTrue();
		assertThat(Files.isRegularFile(audioFile)).isTrue();
		assertThat(Files.size(audioFile)).isGreaterThan(0L);
	}

	// ============ textCount 统计修正（Task 9） ============

	@Test
	@DisplayName("buildSummary: EmbeddedResource.resource() 为 null 时 textCount 不包含未识别内容")
	void buildSummary_resource为null_textCount准确() throws Exception {
		// given：通过反射调用 private buildSummary 方法
		// ponytail: EmbeddedResource.resource() 为 null 的场景在 JSON 反序列化路径下不会出现
		// （parseEmbeddedResource 总是构造非 null 的 TextResourceContents 兜底），此测试直接验证
		// buildSummary 的算术逻辑：unrecognizedCount 不计入 textCount，避免 summary 误导
		Method method = McpToolCallbackWrapper.class.getDeclaredMethod("buildSummary", int.class, int.class, int.class,
				int.class, int.class, List.class);
		method.setAccessible(true);

		// when：total=3（1 text + 1 image + 1 null-resource），unrecognizedCount=1
		String summary = (String) method.invoke(wrapper, 3, 1, 0, 0, 1, List.of());

		// then：textCount = 3 - 1(image) - 0(audio) - 0(resource) - 1(unrecognized) = 1
		assertThat(summary).contains("contents=3").contains("texts=1").contains("images=1");
	}

	// ============ mimeType null 兜底（Task 11.4） ============

	@Test
	@DisplayName("mediaToFile: mimeType 为 null 时用 application/octet-stream 兜底，不构造畸形 data:null URI")
	void mediaToFile_mimeType为null_用默认值兜底() throws Exception {
		// given：通过反射直接调用 private mediaToFile 方法，传入 mimeType=null
		// ponytail: McpSchema.ImageContent/AudioContent record 构造器对 mimeType 做了 notNull
		// 校验，
		// 正常路径下 mimeType 永远非 null。此测试验证 mediaToFile 的信任边界 null 兜底逻辑本身正确
		// （防御未来 SDK 放松校验或反射/序列化路径绕过构造器的边界场景）
		Method method = McpToolCallbackWrapper.class.getDeclaredMethod("mediaToFile", String.class, String.class,
				String.class, String.class, Path.class, SessionId.class);
		method.setAccessible(true);

		// when：mimeType=null，data 是合法 base64（"AAAA" 解码为 3 字节）
		ToolFileContent result = (ToolFileContent) method.invoke(wrapper, "AAAA", null, "mcp_image_", "mcp_image_data",
				tempCwd, SessionId.create());

		// then：落盘成功（effectiveMime 用 DEFAULT_MIME_TYPE 兜底，不影响 Files.write）
		assertThat(result.name()).startsWith("mcp_image_");
		assertThat(result.source()).contains("tool-output");

		// then：文件确实落盘
		Path file = Path.of(result.source());
		assertThat(Files.exists(file)).isTrue();
		assertThat(Files.isRegularFile(file)).isTrue();
	}

}
