package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.yuemo.ai.chat.domain.constants.ToolContextKeys;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolFileContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.chat.gateway.AdvisorConstants;
import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolCallback;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.AtomicFileWriter;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import lombok.extern.slf4j.Slf4j;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP 工具回调包装器：直接持有 {@link McpSyncClient}，绕过 {@link SyncMcpToolCallback} 的 JSON
 * 序列化往返，补充大文本截断、结构化输出与事件上报。
 *
 * <p>
 * <b>设计动机</b>：原方案经 {@link SyncMcpToolCallback#call} 调用，其内部先调
 * {@link McpSyncClient#callTool} 拿到 {@link CallToolResult}（含 {@code List<Content>}）， 再用
 * {@code JsonHelper.toJson(response.content())} 序列化为 JSON 字符串返回， 本包装器又需反序列化回来——
 * 这是不必要的 JSON 序列化→反序列化往返。 现直接持有 {@link McpSyncClient}，调
 * {@link McpSyncClient#callTool} 后直接用 {@link CallToolResult#content()} 拿 {@code List<Content>}，
 * 消除约 100 行手动 JSON 解析代码（原 parseContents/parseContentNode/parseContentByType/parseEmbeddedResource）。
 * </p>
 *
 * <p>
 * <b>调用链路</b>：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant SA as Spring AI
 *     participant W as McpToolCallbackWrapper
 *     participant C as McpSyncClient
 *     participant OS as ToolOutputStore
 *     participant CB as StreamCallbacks
 *     SA->>W: call(toolInput, ctx)
 *     W->>W: 从 ctx 拿 toolCallId/callbacks/cwd
 *     W->>C: callTool(CallToolRequest)
 *     alt 成功
 *         C-->>W: CallToolResult(List<Content>)
 *         W->>W: 分类 Text/Image/Audio/Resource → rawContent + summary
 *         W->>OS: bound(structured, content, cwd)
 *         OS-->>W: BoundResult(截断后 content + outputPaths)
 *         W->>W: 构造 McpToolOutput + ToolResult
 *         W->>CB: onToolSuccess(toolCallId, toolName, result)
 *         W-->>SA: 截断后 LLM 文本
 *     else 失败（isError=true 或异常）
 *         C-->>W: 抛异常或 isError=true
 *         W->>CB: onToolFail(toolCallId, toolName, error)
 *         W-->>SA: 错误文本
 *     end
 * ```
 * @formatter:on
 *
 * <p>
 * <b>失败语义</b>：{@link McpSyncClient#callTool} 在网络异常时抛 {@link Exception}，落入 catch (Exception) 兜底；
 * MCP server 返回 {@code isError=true} 时，与 {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}
 * 失败路径一致——短路不进入 ToolOutputStore.bound，直接从 content 提取错误文本走 reportFailure。
 * 两种失败统一用 {@link ToolResultCode#EXECUTION_FAILED} 错误码上报 ToolFailed，message 取原文给 LLM 做精准决策。
 * </p>
 *
 * <p>
 * <b>ImageContent 处理</b>：MCP server 返回的 {@link McpSchema.ImageContent} 含 base64 编码的图片数据。
 * 本包装器把 base64 解码后写到 {@link WorkspaceLayout#toolOutputDir}（与 ToolOutputStore 共用目录），
 * 构造 {@link ToolFileContent}（source 为文件绝对路径），让前端通过路径访问图片，避免 base64 撑爆 LLM 上下文。
 * </p>
 *
 * <p>
 * <b>EmbeddedResource 处理</b>：{@link McpSchema.EmbeddedResource} 携带 {@link McpSchema.ResourceContents}
 * （含 URI 和 mimeType）。本包装器把 URI 和 mimeType 记录到 contentSummary， 若是
 * {@link McpSchema.TextResourceContents} 还会把 text 加入 rawContent 喂给 LLM。
 * </p>
 */
@Slf4j
public class McpToolCallbackWrapper implements YuemoToolCallback {

	/** 图片附件文件名前缀 */
	private static final String IMAGE_FILE_PREFIX = "mcp_image_";

	/** 音频附件文件名前缀 */
	private static final String AUDIO_FILE_PREFIX = "mcp_audio_";

	/** 图片附件落盘失败时的兜底文件名（data URI 模式） */
	private static final String IMAGE_FALLBACK_NAME = "mcp_image_data";

	/** 音频附件落盘失败时的兜底文件名（data URI 模式） */
	private static final String AUDIO_FALLBACK_NAME = "mcp_audio_data";

	/**
	 * MIME 类型缺失时的兜底值。
	 * <p>
	 * MCP server 返回的 ImageContent/AudioContent 理论上必带 mimeType，但实际可能不合规。
	 * 此处属于信任边界处理（非配置消费端）， 用通用二进制流类型兜底，避免构造出 {@code data:null;base64,...} 这种畸形 URI。
	 * </p>
	 */
	private static final String DEFAULT_MIME_TYPE = "application/octet-stream";

	/** 空参数 JSON 兜底（MCP server 要求 arguments 非 null） */
	private static final String EMPTY_JSON = "{}";

	private final McpSyncClient mcpClient;

	private final McpSchema.Tool tool;

	private final String serverName;

	/** 带前缀的工具名（如 {@code mcp__filesystem__read_file}），用于 {@link ToolDefinition} */
	private final String prefixedToolName;

	private final ToolOutputStore toolOutputStore;

	private final ObjectMapper objectMapper;

	/** 用于按 sessionId 反查 parentSessionId（定位子 session 的工具输出目录） */
	private final SessionPathCache sessionPathCache;

	/**
	 * 构造 MCP 工具回调包装器。
	 * @param mcpClient MCP 同步客户端（直接调用 callTool，绕过 SyncMcpToolCallback 的 JSON 序列化往返）
	 * @param tool MCP server 返回的原始 {@link McpSchema.Tool} 元数据
	 * @param serverName 归属的 MCP server 名称
	 * @param prefixedToolName 带前缀的工具名（如 {@code mcp__server__tool}），用于
	 * {@link ToolDefinition}
	 * @param toolOutputStore 工具输出外置存储（大文本截断）
	 * @param objectMapper Jackson 3.x ObjectMapper（用于解析工具入参 JSON → Map）
	 * @param sessionPathCache 会话路径缓存（反查 parentSessionId 定位子 session 工具输出目录）
	 */
	public McpToolCallbackWrapper(McpSyncClient mcpClient, McpSchema.Tool tool, String serverName,
			String prefixedToolName, ToolOutputStore toolOutputStore, ObjectMapper objectMapper,
			SessionPathCache sessionPathCache) {
		this.mcpClient = mcpClient;
		this.tool = tool;
		this.serverName = serverName;
		this.prefixedToolName = prefixedToolName;
		this.toolOutputStore = toolOutputStore;
		this.objectMapper = objectMapper;
		this.sessionPathCache = sessionPathCache;
	}

	@Override
	public ToolDefinition getToolDefinition() {
		return McpToolUtils.createToolDefinition(prefixedToolName, tool);
	}

	/**
	 * 解析 MCP 工具的 {@link ToolCategory}（{@link YuemoToolCallback} 契约实现）。
	 *
	 * <p>
	 * 读取 {@link McpSchema.Tool#annotations()}（{@link McpSchema.ToolAnnotations}）的 hint
	 * 字段,按 spec 映射规则推断工具危险类别。
	 * </p>
	 *
	 * <p>
	 * <b>映射规则</b>（按优先级从高到低）：
	 * </p>
	 * <ol>
	 * <li>{@code destructiveHint=true} → {@link ToolCategory#MUTATE_FILE}<br>
	 * 破坏性操作即使同时声明 {@code readOnlyHint=true} 也按破坏性处理（更安全原则: 防止"只读标签误用"导致破坏性操作被 DEFAULT
	 * 模式直接放行）</li>
	 * <li>{@code readOnlyHint=true} → {@link ToolCategory#READ_ONLY}</li>
	 * <li>{@code openWorldHint=true} → {@link ToolCategory#NETWORK}<br>
	 * 访问外部世界（网络）的工具按网络类处理</li>
	 * <li>均未声明或 annotations 为 null → 返回 {@code null}（走"未识别"列,DEFAULT→Ask）</li>
	 * </ol>
	 *
	 * <p>
	 * <b>spec 注记</b>：spec 文档中提到的 {@code McpSchema.Annotations} 实际指
	 * {@link McpSchema.ToolAnnotations}（MCP 协议中 Tool 专属的 hints,与 Resource 通用的
	 * {@link McpSchema.Annotations} 区分）。{@code idempotentHint} 当前不参与映射（无对应
	 * {@link ToolCategory} 值）。
	 * </p>
	 *
	 * <p>
	 * <b>Boolean 装箱处理</b>：{@link McpSchema.ToolAnnotations} 的 hint 字段类型为
	 * {@code Boolean}（装箱类型）,未声明时为 {@code null}。用 {@code Boolean.TRUE.equals(...)} 判等,既兼容
	 * {@code null}（返回 false）,又避免拆箱 NPE。
	 * </p>
	 * @return 工具危险类别；annotations 为 null 或所有 hint 均未声明时返回 null
	 */
	@Override
	public ToolCategory toolCategory() {
		McpSchema.ToolAnnotations annotations = tool.annotations();
		if (annotations == null) {
			return null;
		}
		// 破坏性优先:即使同时声明 readOnly 也按破坏性处理,避免只读标签误用导致危险操作被放行
		if (Boolean.TRUE.equals(annotations.destructiveHint())) {
			return ToolCategory.MUTATE_FILE;
		}
		if (Boolean.TRUE.equals(annotations.readOnlyHint())) {
			return ToolCategory.READ_ONLY;
		}
		if (Boolean.TRUE.equals(annotations.openWorldHint())) {
			return ToolCategory.NETWORK;
		}
		return null;
	}

	/**
	 * MCP 工具不支持权限规则 pattern 匹配（{@link YuemoToolCallback} 契约实现）。
	 * <p>
	 * MCP 工具的 inputSchema 是动态 JSON Schema,本地无强类型 {@code ToolInput} 可反序列化, 无法提取 file_path
	 * / command 等字段。返回 null 表示仅按工具名 permission 匹配。
	 * </p>
	 */
	@Override
	public String extractPermissionInput(String inputJson) {
		return null;
	}

	/**
	 * MCP 工具不支持路径越权预检查（{@link YuemoToolCallback} 契约实现）。
	 * <p>
	 * 同 {@link #extractPermissionInput} 的原因:MCP inputSchema 动态,本地无法提取文件系统路径。 返回 null 表示走原
	 * strict 路径,由 ParallelToolCallingManager 兜底跳过预检查。
	 * </p>
	 */
	@Override
	public String extractToolPath(String inputJson) {
		return null;
	}

	@Override
	public String call(String toolInput) {
		throw new UnsupportedOperationException("MCP 工具执行需要 ToolContext 注入 cwd 等状态，请使用 call(String, ToolContext)");
	}

	@Override
	public String call(String toolInput, ToolContext ctx) {
		// 1. 取 toolCallId（LLM tool_call.id，必须原样回传配对；由 ParallelToolCallingManager
		// 无条件注入，契约保证非 null）
		String toolCallId = (String) ctx.getContext().get(ToolContextKeys.TOOL_CALL_ID_KEY);
		// 经 callback 端口（CTX_STREAM_CALLBACKS）上报工具成功/失败事件
		StreamCallbacks callbacks = AdvisorConstants.streamCallbacks(ctx.getContext());
		String toolName = prefixedToolName;

		try {
			// 2. workspace 经 callbacks 端口查询（与 DomainToolCallbackAdapter 一致，置于 try 内
			// 让回调端口异常也能走 reportFailure 路径）
			Workspace workspace = callbacks.currentWorkspace();
			Path cwd = workspace.cwd();

			// 3. 空参数兜底（MCP server 要求 arguments 非 null）
			if (toolInput == null || toolInput.isBlank()) {
				toolInput = EMPTY_JSON;
			}
			// 4. 解析参数 JSON → Map<String, Object>
			Map<String, Object> arguments = objectMapper.readValue(toolInput, new TypeReference<Map<String, Object>>() {
			});
			// 5. 转换 ToolContext → MCP meta（过滤内部 key + null 值）
			Map<String, Object> meta = ToolContextToMcpMetaConverter.defaultConverter().convert(ctx);
			// 6. 构造 CallToolRequest 并调用（用原始 tool.name()，非 prefixedToolName）
			CallToolRequest request = CallToolRequest.builder()
				.name(tool.name())
				.arguments(arguments)
				.meta(meta)
				.build();
			CallToolResult response = mcpClient.callTool(request);
			// 7. isError 检查：MCP server 主动返回错误时，与 DomainToolCallbackAdapter 失败路径一致——
			// 短路不进入 ToolOutputStore.bound，直接从 content 提取错误文本走 reportFailure
			if (Boolean.TRUE.equals(response.isError())) {
				ParsedContent errorParsed = parseToToolContent(response.content(), cwd, callbacks.currentSessionId());
				String message = YuemoToolCallback.joinLlmText(errorParsed.rawContent());
				log.error("[MCP-TOOL] {} 调用失败 (isError=true): {}", toolName, message);
				return YuemoToolCallback.reportFailure(callbacks, toolCallId, toolName, message,
						ToolResultCode.EXECUTION_FAILED);
			}
			// 8. 直接用 result.content() 拿 List<Content>，分类处理 → rawContent + summary
			ParsedContent parsed = parseToToolContent(response.content(), cwd, callbacks.currentSessionId());
			// 9. 调 ToolOutputStore.bound 截断大文本；复用原始 structured（与
			// DomainToolCallbackAdapter
			// 一致，ToolResult.structured.content 保留原始 rawContent，bound 后的 content 经
			// ToolResult.content 单独传递，outputPaths 经 ToolResult.outputPaths 传递）
			McpToolOutput structured = new McpToolOutput(serverName, tool.name(), parsed.summary(),
					parsed.rawContent());
			ToolOutputStore.BoundResult bound = toolOutputStore.bound(structured, parsed.rawContent(), cwd,
					callbacks.currentSessionId(), toolCallId);
			// 10. 上报 ToolSuccess 并返回截断后 LLM 文本（structured 给前端含原始 rawContent，
			// bound content + outputPaths 给 LLM/前端）
			return YuemoToolCallback.completeSuccess(callbacks, toolCallId, toolName, structured, bound);
		}
		catch (Exception e) {
			// MCP SDK 网络异常 + 其他未识别异常兜底
			log.error("[MCP-TOOL] {} 包装器执行异常", toolName, e);
			return YuemoToolCallback.reportFailure(callbacks, toolCallId, toolName, e.getMessage(),
					ToolResultCode.EXECUTION_FAILED);
		}
	}

	/**
	 * 直接遍历 {@link CallToolResult#content()} 做 instanceof 分类处理。
	 * <p>
	 * 绕过 JSON 序列化往返后，MCP SDK 已通过 {@code @JsonTypeInfo} + {@code @JsonSubTypes} 正确反序列化
	 * 为具体子类型（{@link McpSchema.TextContent}/{@link McpSchema.ImageContent}/
	 * {@link McpSchema.AudioContent}/{@link McpSchema.EmbeddedResource}/{@link McpSchema.ResourceLink}），
	 * 直接用 instanceof 即可精确分类，无需手动 JSON 字段判别。
	 * </p>
	 * @param contents MCP server 返回的 content 列表（已由 SDK 反序列化为具体子类型）
	 * @param cwd 工作目录（用于媒体文件落盘）
	 * @param sessionId 会话 ID（用于定位 per-session 工具输出子目录）
	 * @return 解析结果（rawContent + summary）
	 */
	private ParsedContent parseToToolContent(List<McpSchema.Content> contents, Path cwd, SessionId sessionId) {
		List<ToolContent> rawContent = new ArrayList<>();
		int imageCount = 0;
		int audioCount = 0;
		int resourceCount = 0;
		int unrecognizedCount = 0;
		List<String> resourceUris = new ArrayList<>();
		for (McpSchema.Content c : contents) {
			if (c instanceof McpSchema.TextContent tc) {
				rawContent.add(new ToolTextContent(tc.text()));
			}
			else if (c instanceof McpSchema.ImageContent ic) {
				ToolFileContent file = imageToFile(ic, cwd, sessionId);
				rawContent.add(file);
				imageCount++;
			}
			else if (c instanceof McpSchema.AudioContent ac) {
				// AudioContent 独立处理（SDK 已正确反序列化，不再降级为 Image）
				ToolFileContent file = audioToFile(ac, cwd, sessionId);
				rawContent.add(file);
				audioCount++;
			}
			else if (c instanceof McpSchema.EmbeddedResource er) {
				McpSchema.ResourceContents res = er.resource();
				if (res != null) {
					resourceCount++;
					resourceUris.add(res.uri());
					// TextResourceContents 把 text 加入 rawContent 喂给 LLM
					if (res instanceof McpSchema.TextResourceContents trc && trc.text() != null) {
						rawContent.add(new ToolTextContent(trc.text()));
					}
				}
				else {
					// resource 为 null 的 EmbeddedResource 既非文本也非图片/音频/有效资源，
					// 用独立计数器统计，避免 textCount 偏大（total 仍反映 Content 总数）
					unrecognizedCount++;
				}
			}
			else if (c instanceof McpSchema.ResourceLink rl) {
				// ResourceLink：MCP 2.0 新增子类型，含 name/uri/description/mimeType
				resourceCount++;
				resourceUris.add(rl.uri());
			}
			else {
				// 未知子类型（SDK 未来版本可能新增），降级为文本
				unrecognizedCount++;
			}
		}
		String summary = buildSummary(contents.size(), imageCount, audioCount, resourceCount, unrecognizedCount,
				resourceUris);
		return new ParsedContent(rawContent, summary);
	}

	/**
	 * MCP content 解析中间结果。
	 *
	 * @param rawContent 分类处理后的 content 列表
	 * @param summary 内容摘要（供前端预览）
	 */
	private record ParsedContent(List<ToolContent> rawContent, String summary) {
	}

	/**
	 * 把 {@link McpSchema.ImageContent} 的 base64 data 解码后写到工具输出目录，构造
	 * {@link ToolFileContent}。
	 * <p>
	 * 文件路径：{@code ~/.yuemoagent/projects/<sanitize(cwd)>/tool-output/mcp_image_<id>}， 与
	 * {@link ToolOutputStore} 共用目录。文件名用 {@link OrderedId#ascending()} 保证全局有序且不冲突。
	 * </p>
	 * <p>
	 * 写入失败时降级为 {@link ToolFileContent}，source 字段填 data
	 * URI（{@code data:<mimeType>;base64,<data>}）， 让前端按 mimeType 兜底渲染，不阻塞工具流程。
	 * </p>
	 */
	private ToolFileContent imageToFile(McpSchema.ImageContent ic, Path cwd, SessionId sessionId) {
		return mediaToFile(ic.data(), ic.mimeType(), IMAGE_FILE_PREFIX, IMAGE_FALLBACK_NAME, cwd, sessionId);
	}

	/**
	 * 把 {@link McpSchema.AudioContent} 的 base64 data 解码后写到工具输出目录，构造
	 * {@link ToolFileContent}。
	 * <p>
	 * 与 {@link #imageToFile} 共用 {@link #mediaToFile} 落盘逻辑——AudioContent 与 ImageContent
	 * 结构相同（data + mimeType），仅文件名前缀和兜底名不同。前端按 mimeType 区分渲染。
	 * </p>
	 */
	private ToolFileContent audioToFile(McpSchema.AudioContent ac, Path cwd, SessionId sessionId) {
		return mediaToFile(ac.data(), ac.mimeType(), AUDIO_FILE_PREFIX, AUDIO_FALLBACK_NAME, cwd, sessionId);
	}

	/**
	 * 把 base64 编码的媒体数据解码后写到工具输出目录，构造 {@link ToolFileContent}。
	 * <p>
	 * 图片和音频共用此方法，差异点（文件名前缀、兜底名）通过参数注入。mimeType 为 null 时用 {@link #DEFAULT_MIME_TYPE}
	 * 兜底，避免构造出 {@code data:null;base64,...} 畸形 URI。
	 * </p>
	 * @param data base64 编码的媒体数据
	 * @param mimeType MIME 类型（为 null 时用 {@link #DEFAULT_MIME_TYPE} 兜底）
	 * @param filePrefix 文件名前缀（如 {@link #IMAGE_FILE_PREFIX}）
	 * @param fallbackName 处理失败时的兜底文件名（如 {@link #IMAGE_FALLBACK_NAME}）
	 * @param cwd 工作目录（用于解析工具输出目录）
	 * @param sessionId 会话 ID（用于定位 per-session 工具输出子目录）
	 * @return 落盘成功的 {@link ToolFileContent}；解码或落盘失败时降级为 data URI
	 */
	private ToolFileContent mediaToFile(String data, String mimeType, String filePrefix, String fallbackName, Path cwd,
			SessionId sessionId) {
		String effectiveMime = (mimeType != null) ? mimeType : DEFAULT_MIME_TYPE;
		try {
			byte[] bytes = Base64.getDecoder().decode(data);
			SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
			Path dir = WorkspaceLayout.toolOutputDir(cwd, sessionId, parentSid);
			AtomicFileWriter.ensureDirectoryExists(dir);
			String id = OrderedId.ascending();
			String extension = mimeTypeToExtension(effectiveMime);
			String fileName = filePrefix + id + extension;
			Path file = dir.resolve(fileName);
			Files.write(file, bytes);
			return new ToolFileContent(fileName, file.toAbsolutePath().toString());
		}
		catch (IOException | RuntimeException e) {
			// IOException=落盘失败，RuntimeException=base64 解码失败（IllegalArgumentException）。
			// 两者都降级为 data URI，不阻塞工具流程（MCP server 数据属信任边界，不可信）。
			log.warn("[MCP-TOOL] 媒体附件解码/落盘失败，降级为 data URI: {}", e.getMessage());
			return new ToolFileContent(fallbackName, "data:" + effectiveMime + ";base64," + data);
		}
	}

	/**
	 * 把 mimeType 映射为文件扩展名。
	 * <p>
	 * ponytail: 仅覆盖常见图片/音频 mimeType，未识别的返回空串（文件名不带扩展名）。 天花板：若 MCP server 返回非标准 mimeType（如
	 * image/webp2），文件名会缺扩展名，前端按 mimeType 渲染不受影响。
	 * </p>
	 */
	private String mimeTypeToExtension(String mimeType) {
		if (mimeType == null) {
			return "";
		}
		return switch (mimeType.toLowerCase()) {
			case "image/png" -> ".png";
			case "image/jpeg", "image/jpg" -> ".jpg";
			case "image/gif" -> ".gif";
			case "image/webp" -> ".webp";
			case "image/svg+xml" -> ".svg";
			case "audio/wav", "audio/wave", "audio/x-wav" -> ".wav";
			case "audio/mpeg", "audio/mp3" -> ".mp3";
			case "audio/ogg" -> ".ogg";
			case "audio/webm" -> ".webm";
			case "audio/aac" -> ".aac";
			case "audio/mp4", "audio/m4a" -> ".m4a";
			case "audio/flac" -> ".flac";
			default -> "";
		};
	}

	/**
	 * 构造内容摘要。
	 * <p>
	 * 格式：{@code contents=N,texts=M,images=K[,audios=A],resources=L;uris=[...]}，供前端快速预览。
	 * URI 列表截断前 3 个， 避免摘要过长。
	 * </p>
	 * <p>
	 * textCount 计算排除所有非文本内容（image/audio/resource/null-resource），避免 summary
	 * 误导。{@code audios} 字段仅当 audioCount &gt; 0 时输出，保持与历史 summary 格式兼容（无音频场景的 16
	 * 个既有测试断言不变）。
	 * </p>
	 * @param total Content 总数（含未识别的 EmbeddedResource）
	 * @param imageCount 图片数量
	 * @param audioCount 音频数量
	 * @param resourceCount 有效 EmbeddedResource 数量（resource 非空）
	 * @param unrecognizedCount 未识别内容数量（resource 为 null 的 EmbeddedResource）
	 * @param resourceUris 资源 URI 列表
	 * @return 摘要字符串
	 */
	private String buildSummary(int total, int imageCount, int audioCount, int resourceCount, int unrecognizedCount,
			List<String> resourceUris) {
		int textCount = total - imageCount - audioCount - resourceCount - unrecognizedCount;
		StringBuilder sb = new StringBuilder();
		sb.append("contents=").append(total);
		sb.append(",texts=").append(textCount);
		sb.append(",images=").append(imageCount);
		if (audioCount > 0) {
			sb.append(",audios=").append(audioCount);
		}
		sb.append(",resources=").append(resourceCount);
		if (!resourceUris.isEmpty()) {
			sb.append(";uris=[");
			int limit = Math.min(3, resourceUris.size());
			for (int i = 0; i < limit; i++) {
				if (i > 0) {
					sb.append(",");
				}
				sb.append(resourceUris.get(i));
			}
			if (resourceUris.size() > limit) {
				sb.append(",...(").append(resourceUris.size() - limit).append(" more)");
			}
			sb.append("]");
		}
		return sb.toString();
	}

}
