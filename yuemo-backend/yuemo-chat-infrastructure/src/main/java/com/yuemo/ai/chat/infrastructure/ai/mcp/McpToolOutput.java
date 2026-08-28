package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;

import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;

/**
 * MCP 工具结构化输出（前端时间线渲染用）。
 *
 * <p>
 * 由 {@link McpToolCallbackWrapper} 在 MCP 工具执行成功后构造，经 SSE 推送到前端
 * {@code ToolPart.state.structured} 字段。前端按 {@code kind="mcp"} 判别，渲染 MCP 工具的来源 server、
 * 原始工具名、内容摘要与附件内容块。
 * </p>
 *
 * <p>
 * <b>归属选择</b>：与 infrastructure 层其他 *Output 一样放在 infrastructure 层，但 <b>不实现</b>
 * {@code ToolOutput}（sealed interface，permits 列表收敛内置工具变体）。MCP 工具是运行时动态发现的， 不应编译期固化到
 * sealed permits 列表里。本类直接 implements 域层接口 {@link ToolStructuredOutput}， 通过
 * {@link com.yuemo.ai.chat.infrastructure.config.JacksonConfig#toolOutputSubtypesCustomizer()}
 * 注册子类型让 Jackson 通过 {@code kind} 字段反序列化。
 * </p>
 *
 * <p>
 * <b>字段语义</b>（与内置 {@code ToolOutput} 子类风格一致，不携带 outputPaths 字段）：
 * </p>
 * <ul>
 * <li>{@code serverName} —— MCP server 名称，前端展示来源标识</li>
 * <li>{@code originalName} —— MCP server 返回的原始工具名（不带 {@code mcp__} 前缀），便于前端溯源</li>
 * <li>{@code contentSummary} —— 内容摘要（文本条数/图片数/资源数），帮助前端快速预览</li>
 * <li>{@code content} —— MCP server 返回的原始 rawContent（未经 ToolOutputStore 截断）。 与
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter} 的
 * {@code ToolOutput} 子类风格一致：structured.content 保留工具原始输出，bound 后的截断内容 经
 * {@link com.yuemo.ai.chat.domain.model.session.event.ToolResult#content()} 单独传递。
 * 前端若需展示截断后的预览，应从 {@code ToolResult.content} 读取，而非本字段</li>
 * </ul>
 *
 * <p>
 * <b>不携带 outputPaths 字段</b>：与内置 {@code ToolOutput} 子类（ReadOutput/WriteOutput/GrepOutput
 * 等均无 outputPaths 字段）一致。外置文件路径完全由
 * {@link com.yuemo.ai.chat.domain.model.session.event.ToolResult#outputPaths()} 承载， 经 SSE
 * 顶层字段推送到前端，不嵌套在 structured 里。
 * </p>
 *
 * @param serverName MCP server 名称
 * @param originalName MCP server 返回的原始工具名
 * @param contentSummary 内容摘要
 * @param content MCP server 返回的原始 rawContent（未经截断）
 */
@JsonTypeName(McpToolOutput.KIND)
public record McpToolOutput(String serverName, String originalName, String contentSummary,
		List<ToolContent> content) implements ToolStructuredOutput {

	/** kind 判别字段值，子类 {@code @JsonTypeName} 引用，消除硬编码 */
	public static final String KIND = "mcp";

}
