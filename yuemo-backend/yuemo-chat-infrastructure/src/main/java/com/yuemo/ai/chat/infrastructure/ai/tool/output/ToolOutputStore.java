package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * 工具输出外置存储 —— 控制大文本不撑爆 jsonl 事件流。
 * <p>
 * <b>设计动机</b>：对齐 opencode {@code tool-output-store.ts}。 当工具输出文本（content 拼接或 structured 序列化的
 * JSON）超过 {@link ToolConfigPort.Common#maxOutputLength()} 阈值时， 把完整内容写到独立文件，jsonl 事件流中只保留
 * head + tail 双端预览 + marker（指向外置文件路径）。 这样既保留了 LLM 可读的首尾上下文（尾部常含错误堆栈/最终结果），
 * 又能通过 outputPaths 找回完整内容。
 * </p>
 *
 * <p>
 * <b>双端采样</b>：对齐 opencode {@code boundedPreview}。 把 {@code maxOutputLength} 拆成两半，head 取前
 * {@code maxLen/2} 字符，tail 取后 {@code maxLen/2} 字符，中间插入 marker。 相比单端 head 截断，保留尾部上下文
 * 对长输出（日志、堆栈、源码）尤为关键。
 * </p>
 *
 * <p>
 * <b>无状态设计</b>：本类持有 {@link ToolConfigPort}、{@link ObjectMapper}、{@link SessionPathCache} 三个不可变依赖，
 * {@code cwd} 与 {@code sessionId} 作为 {@link #bound} 方法参数传入。Spring 单例（{@link Component}）， 全应用共享一份，供
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter} 与
 * {@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper} 共用，避免重复构造。
 * </p>
 *
 * <p>
 * <b>外置文件路径</b>：per-session 隔离，主 session 位于
 * {@code <projectDir>/<sessionId>/tool-output/tool_<ascendingId>}，子 session 位于
 * {@code <projectDir>/<parentSessionId>/subagents/<sessionId>/tool-output/tool_<ascendingId>}。 与
 * events.jsonl / meta.json / snapshots/ 同属会话目录树，生命周期与 session 一致：session 不活跃超过阈值时由
 * {@link com.yuemo.ai.chat.application.task.SessionInactiveCleanupTask} 复用 deleteSession 统一清理（对齐
 * Claude Code 的 30 天不活跃清理机制）。
 * </p>
 *
 * <p>
 * 工作流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["bound(structured, content, cwd, sessionId)"] --> B{"content 是否为空?"}
 *     B -- 是 --> C["serializeStructured(structured) → JSON 文本"]
 *     B -- 否 --> D["joinContentText(content)"]
 *     C --> E["text = JSON 文本"]
 *     D --> E
 *     E --> F{"text.length() > maxOutputLength?"}
 *     F -- 否 --> G["返回原 content（或 JSON 文本包装为 ToolTextContent）"]
 *     F -- 是 --> H["写外置文件 tool_<id>（per-session 目录）"]
 *     H --> I["preview = head(maxLen/2) + marker + tail(maxLen/2)"]
 *     I --> J["返回 [ToolTextContent(preview)] + [outputPath]"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ToolOutputStore {

	/** marker 模板，指向外置文件路径 */
	private static final String MARKER_TEMPLATE = "... 输出已截断，完整内容已保存至 %s ...";

	/** 外置文件写入失败时的降级提示模板，%d 为完整文本字符数 */
	private static final String TRUNCATE_FALLBACK_TEMPLATE = "... (输出已截断，共 %d 字符，外置文件写入失败) ...";

	private final ToolConfigPort toolConfigPort;

	private final ObjectMapper objectMapper;

	/** 用于按 sessionId 反查 parentSessionId（定位子 session 的工具输出外置目录） */
	private final SessionPathCache sessionPathCache;

	public ToolOutputStore(ToolConfigPort toolConfigPort, ObjectMapper objectMapper,
			SessionPathCache sessionPathCache) {
		this.toolConfigPort = toolConfigPort;
		this.objectMapper = objectMapper;
		this.sessionPathCache = sessionPathCache;
	}

	/**
	 * 把工具执行结果 bound 为最终给 LLM + 前端的内容。
	 * <p>
	 * <ul>
	 * <li>content 为空时，把 structured 序列化为 pretty JSON 作为 LLM 文本（对齐 opencode
	 * tool-output-store.ts:142-147）</li>
	 * <li>总长度超过 {@code maxOutputLength} 时，外置到独立文件，content 替换为 head + marker + tail
	 * 双端预览</li>
	 * <li>未超过阈值时，原 content 保持不变；若 content 为空则用 JSON 文本包装为 ToolTextContent</li>
	 * </ul>
	 * </p>
	 * @param structured 工具结构化数据，可 null
	 * @param content 工具原始 content 列表，可空
	 * @param cwd 工作区主工作目录，用于定位项目级 tool-output 目录
	 * @param sessionId 会话 ID，用于定位 per-session 外置子目录（生命周期与 session 一致）
	 * @param toolCallId 工具调用 ID（作为外置文件名，保证同一调用天然幂等）
	 * @return bound 后的最终 content + 外置文件路径列表
	 */
	public BoundResult bound(ToolStructuredOutput structured, List<ToolContent> content, Path cwd, SessionId sessionId,
			String toolCallId) {
		String text = toLlmText(content, structured);
		if (text.isEmpty()) {
			return new BoundResult(content != null ? content : List.of(), List.of());
		}

		int maxLen = toolConfigPort.common().maxOutputLength();
		if (text.length() <= maxLen) {
			// 未超阈值：若 content 原本为空（走 structured JSON 兜底），用 JSON 文本包装为 ToolTextContent；
			// 否则保持原 content
			List<ToolContent> finalContent = (content == null || content.isEmpty()) ? List.of(new ToolTextContent(text))
					: content;
			return new BoundResult(finalContent, List.of());
		}

		// 超阈值：外置到独立文件（per-session 目录）
		String outputPath = writeToFile(text, cwd, sessionId, toolCallId);
		String marker = (outputPath != null) ? String.format(MARKER_TEMPLATE, outputPath)
				: String.format(TRUNCATE_FALLBACK_TEMPLATE, text.length());
		String preview = boundedPreview(text, marker, maxLen);
		List<String> paths = (outputPath != null) ? List.of(outputPath) : List.of();
		return new BoundResult(List.of(new ToolTextContent(preview)), paths);
	}

	/**
	 * 把文本写到外置文件，返回 head+marker+tail 双端预览。
	 * <p>
	 * 供 ToolResultBudget（Layer 0 per-turn 聚合预算裁剪）复用，与 {@link #bound} 共享落盘逻辑， 但使用独立的
	 * preview 长度参数（budgetPreviewChars 通常远小于 maxOutputLength）。
	 * </p>
	 * @param text 完整文本
	 * @param previewChars preview 最大字符数（head+tail 总和上限）
	 * @param cwd 工作区主工作目录
	 * @param sessionId 会话 ID，用于定位 per-session 外置子目录
	 * @param toolCallId 工具调用 ID（作为外置文件名，保证同一调用天然幂等）
	 * @return head+marker+tail 拼接的预览文本
	 */
	public String persistAndPreview(String text, int previewChars, Path cwd, SessionId sessionId, String toolCallId) {
		String outputPath = writeToFile(text, cwd, sessionId, toolCallId);
		String marker = (outputPath != null) ? String.format(MARKER_TEMPLATE, outputPath)
				: String.format(TRUNCATE_FALLBACK_TEMPLATE, text.length());
		return boundedPreview(text, marker, previewChars);
	}

	/**
	 * 双端采样预览 —— head + marker + tail。
	 * <p>
	 * 对齐 opencode {@code boundedPreview}（tool-output-store.ts:97-103）。 把 {@code maxLen}
	 * 拆成两半： head 取前 {@code maxLen/2} 字符，tail 取后 {@code maxLen/2} 字符，中间用 marker 分隔。 当 text
	 * 长度不超过 {@code maxLen/2} 时（理论上不会发生，因调用前已判断超阈值），退化为单端 head + marker。
	 * </p>
	 * @param text 完整文本
	 * @param marker 截断 marker（含外置文件路径或降级提示）
	 * @param maxLen 预览最大字符数（head + tail 总和上限）
	 * @return head + marker + tail 拼接的预览文本
	 */
	private String boundedPreview(String text, String marker, int maxLen) {
		int halfLen = maxLen / 2;
		String head = text.substring(0, Math.min(halfLen, text.length()));
		// text.length() > maxLen 时才走到此方法，故 text.length() - halfLen > halfLen，tail 与 head
		// 不重叠
		String tail = text.length() > maxLen ? text.substring(text.length() - halfLen) : "";
		return tail.isEmpty() ? head + "\n\n" + marker : head + "\n\n" + marker + "\n\n" + tail;
	}

	/**
	 * 计算给 LLM 的实际文本。
	 * <p>
	 * content 非空时拼接所有 {@link ToolTextContent} 的 text（用换行分隔）； content 为空时把 structured 序列化为
	 * pretty JSON 字符串（对齐 opencode tool-output-store.ts:142-147）。
	 * </p>
	 */
	private String toLlmText(List<ToolContent> content, ToolStructuredOutput structured) {
		if (content != null && !content.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (ToolContent c : content) {
				if (c instanceof ToolTextContent(String text)) {
					if (!sb.isEmpty()) {
						sb.append("\n");
					}
					sb.append(text);
				}
			}
			return sb.toString();
		}
		return serializeStructured(structured);
	}

	/**
	 * 把 structured 序列化为 pretty JSON 字符串。
	 * <p>
	 * ponytail：用 {@link ObjectMapper#writerWithDefaultPrettyPrinter()} 保持与
	 * {@code LlmHttpTrafficLogger.java} 一致的缩进风格。 序列化失败时降级为
	 * {@code String.valueOf(structured)}， 不抛异常以阻塞工具流程。
	 * </p>
	 */
	private String serializeStructured(ToolStructuredOutput structured) {
		if (structured == null) {
			return "";
		}
		try {
			return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(structured);
		}
		catch (Exception e) {
			log.warn("[TOOL_OUTPUT_STORE] 序列化 structured 失败，降级为 toString: {}", e.getMessage());
			return String.valueOf(structured);
		}
	}

	/**
	 * 把完整文本写到外置文件。
	 * <p>
	 * 文件路径：per-session 隔离，主 session 为
	 * {@code <projectDir>/<sessionId>/tool-output/tool_<toolCallId>}，子 session 为
	 * {@code <projectDir>/<parentSessionId>/subagents/<sessionId>/tool-output/tool_<toolCallId>}。
	 * 文件名用工具调用 ID（经 {@link #sanitizeToolCallId} 清洗）保证： ①文件名安全（无法路径穿越）；②同一调用天然幂等—— 工具完成时
	 * {@link #bound} 与 Layer0 预算裁剪 {@link #persistAndPreview} 复用同一 toolCallId，
	 * 即使先后触发也写同一文件（内容相同，覆盖无副作用），从根上杜绝重复外置。
	 * </p>
	 * @param text 完整文本
	 * @param cwd 工作区主工作目录，用于定位项目级会话根目录
	 * @param sessionId 会话 ID，用于定位 per-session 外置子目录
	 * @param toolCallId 工具调用 ID（清洗后作为文件名）
	 * @return 文件绝对路径字符串；写入失败时返回 null（由调用方降级处理）
	 */
	private String writeToFile(String text, Path cwd, SessionId sessionId, String toolCallId) {
		try {
			SessionId parentSid = sessionPathCache.lookupParentSessionId(sessionId);
			Path dir = WorkspaceLayout.toolOutputDir(cwd, sessionId, parentSid);
			Files.createDirectories(dir);
			Path file = dir.resolve("tool_" + sanitizeToolCallId(toolCallId));
			Files.writeString(file, text, StandardCharsets.UTF_8);
			return file.toAbsolutePath().toString();
		}
		catch (IOException e) {
			log.error("[TOOL_OUTPUT_STORE] 写入外置文件失败", e);
			return null;
		}
	}

	/**
	 * 把 toolCallId 清洗为安全文件名。
	 * <p>
	 * LLM 返回的 tool_call.id 格式不可控（OpenAI {@code call_xxx}、Anthropic {@code toolu_xxx} 等），
	 * 可能含路径分隔符等非法字符，直接用作文件名有路径穿越风险。统一把非 {@code [a-zA-Z0-9_-]} 字符替换为下划线，并截断到 80 字符上限，
	 * 保证文件名安全且长度可控。
	 * </p>
	 * @param toolCallId 原始工具调用 ID（非空，由调用方保证）
	 * @return 清洗后的安全文件名片段
	 */
	private String sanitizeToolCallId(String toolCallId) {
		String safe = toolCallId.replaceAll("[^a-zA-Z0-9_-]", "_");
		return safe.length() > 80 ? safe.substring(0, 80) : safe;
	}

	/**
	 * bound 结果 —— 最终给前端/LLM 的 content 与外置文件路径列表。
	 *
	 * @param content 最终 content 列表（可能含预览 + marker 的 ToolTextContent）
	 * @param outputPaths 外置文件绝对路径列表，空列表表示未外置
	 */
	public record BoundResult(List<ToolContent> content, List<String> outputPaths) {
	}

}
