package com.yuemo.ai.chat.infrastructure.ai.tool;

import java.util.List;

import org.springframework.ai.tool.ToolCallback;

import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;

/**
 * 项目工具回调统一接口（infra 层内部契约）。
 * <p>
 * 在 Spring AI {@link ToolCallback} 之上扩展三个「权限元信息暴露」方法，让
 * {@link com.yuemo.ai.chat.infrastructure.ai.chat.gateway.ParallelToolCallingManager}
 * 能以统一契约从 callback 提取权限决策所需的元数据，消除原 {@code instanceof DomainToolCallbackAdapter} 割裂（MCP
 * 工具被跳过、{@code resolveToolCategory} 接线遗漏等）。
 * </p>
 *
 * <p>
 * <b>为什么不统一执行链路</b>：内置工具走 {@code tool.decide() → ToolExecutor.execute()}（领域决策 + 本地
 * IO），MCP 工具走 {@code delegate.call()}（远程 RPC），两者执行本质不同。强行套同一个执行壳会引入 「伪聚合根」（{@code decide}
 * 永远 Allow）与强类型丢失（{@code inputType=Map.class}），违反 YAGNI。 本接口只统一「权限元信息暴露」这一层，执行链路保持各自路径。
 * </p>
 *
 * <p>
 * <b>方法返回 null 的语义</b>：三个方法均允许返回 {@code null}，表示该工具不参与对应维度的权限评估：
 * </p>
 * <ul>
 * <li>{@code toolCategory()} 返回 null → 按未识别类别处理（PLAN 模式 Deny，其他模式 Ask）</li>
 * <li>{@code extractPermissionInput} 返回 null → 不参与 pattern 匹配，仅按工具名 permission 匹配</li>
 * <li>{@code extractToolPath} 返回 null → 不参与路径越权预检查，走原 strict 路径</li>
 * </ul>
 *
 * <p>
 * <b>实现方</b>：
 * </p>
 * <ul>
 * <li>{@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}：
 * 委托 domain {@code Tool} 聚合根，从强类型 {@code ToolInput} 提取</li>
 * <li>{@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper}：
 * {@code toolCategory} 基于 MCP {@code ToolAnnotations} hints 推断；
 * {@code extractPermissionInput/extractToolPath} 返回 null（MCP inputSchema
 * 动态，本地无法按强类型提取）</li>
 * </ul>
 */
public interface YuemoToolCallback extends ToolCallback {

	/**
	 * 工具的危险类别（供权限矩阵评估）。
	 * @return 工具危险类别；null 表示未声明，按未识别类别处理
	 */
	ToolCategory toolCategory();

	/**
	 * 从输入 JSON 提取权限规则匹配输入（如 file_path、command）。
	 * <p>
	 * 返回的字符串供 {@code PermissionRule.matchesPattern} 匹配（如
	 * {@code *.env}、{@code /secret/*}）。
	 * </p>
	 * @param inputJson 工具输入 JSON 字符串
	 * @return 匹配输入字符串；null 表示不参与 pattern 匹配
	 */
	String extractPermissionInput(String inputJson);

	/**
	 * 从输入 JSON 提取工具要访问的文件系统路径（供路径越权预检查）。
	 * <p>
	 * 与 {@link #extractPermissionInput} 的差异：本方法返回真实文件系统路径（file_path / search root path），
	 * 而非权限规则匹配用的 pattern。
	 * </p>
	 * @param inputJson 工具输入 JSON 字符串
	 * @return 工具要访问的文件系统路径；null 表示不参与路径预检查
	 */
	String extractToolPath(String inputJson);

	// ============ 共享工具方法（static，消除子类重复代码） ============

	/**
	 * 从 bound 后的 content 列表拼接给 LLM 的文本。
	 * <p>
	 * 遍历所有 {@link ToolTextContent}，用换行符拼接。非文本 content（如 {@code ToolFileContent}）不参与拼接。
	 * content 为空时返回空串。
	 * </p>
	 * <p>
	 * 内置工具（{@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}）与
	 * MCP 工具
	 * （{@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper}）的成功路径都调用此方法。
	 * </p>
	 * @param content bound 后的 content 列表
	 * @return 拼接后的 LLM 文本
	 */
	static String joinLlmText(List<ToolContent> content) {
		if (content.isEmpty()) {
			return "";
		}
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

	/**
	 * 上报 ToolFailed 事件并返回错误文本。
	 * <p>
	 * message 保留原文（不走模板拼接），让 LLM 拿到纯净诊断信息做精准决策，code 字段已独立标识错误类型。 message 为 null 时用
	 * {@link ToolResultCode#messageTemplate()} 兜底。
	 * </p>
	 * @param callbacks 事件回调端口
	 * @param toolCallId LLM tool_call.id
	 * @param toolName 工具名
	 * @param message 错误消息原文（可为 null）
	 * @param errorCode 错误码枚举
	 * @return 给 LLM 的错误文本
	 */
	static String reportFailure(StreamCallbacks callbacks, String toolCallId, String toolName, String message,
			ToolResultCode errorCode) {
		ErrorInfo error = new ErrorInfo(message, errorCode.code(), null, errorCode.retryable());
		callbacks.onToolFail(new ToolFailContext(ToolCallId.of(toolCallId), toolName, error, null));
		return (message != null) ? message : errorCode.messageTemplate();
	}

	/**
	 * 上报 ToolSuccess 事件并返回成功文本（成功路径的公共收尾）。
	 * <p>
	 * 内置工具（{@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}）与
	 * MCP 工具（{@link com.yuemo.ai.chat.infrastructure.ai.mcp.McpToolCallbackWrapper}）的成功路径
	 * 都执行「构造 ToolResult → onToolSuccess → joinLlmText」三段，此处统一收敛。
	 * </p>
	 * @param callbacks 事件回调端口
	 * @param toolCallId LLM tool_call.id
	 * @param toolName 工具名
	 * @param structured 结构化输出（给前端展示）
	 * @param bound bound 结果（截断后 content + outputPaths）
	 * @return 给 LLM 的成功文本
	 */
	static String completeSuccess(StreamCallbacks callbacks, String toolCallId, String toolName,
			ToolStructuredOutput structured, ToolOutputStore.BoundResult bound) {
		ToolResult result = new ToolResult(structured, bound.content(), bound.outputPaths());
		callbacks.onToolSuccess(new ToolSuccessContext(ToolCallId.of(toolCallId), toolName, result, null));
		return joinLlmText(bound.content());
	}

}
