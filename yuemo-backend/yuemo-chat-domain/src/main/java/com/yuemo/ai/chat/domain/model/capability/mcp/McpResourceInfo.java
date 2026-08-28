package com.yuemo.ai.chat.domain.model.capability.mcp;

/**
 * MCP 资源元信息值对象（领域用，不依赖 Spring AI / MCP SDK 类型）。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager.listResources(serverName)} 返回， 供内置工具
 * {@code list_mcp_resources} 注入 LLM 工具列表与前端展示使用。 与 MCP SDK 的 {@code McpSchema.Resource}
 * 解耦——后者仅在 infrastructure 层使用。
 * </p>
 *
 * <p>
 * 字段对齐 MCP 协议 2025-06-18 版本的 Resource 定义：{@code uri}/{@code name}/
 * {@code title}/{@code description}/{@code mimeType}。{@code annotations}
 * （audience/priority）当前不暴露给 LLM，仅用于前端展示排序，故未纳入本值对象。
 * </p>
 *
 * <p>
 * {@code serverName} 为本值对象附加字段（非 MCP 协议原生字段），用于在聚合模式（多个 server 资源合并展示） 下标识每条资源来源
 * server，避免 LLM 在 {@code read_mcp_resource} 调用时丢失 serverName 上下文。
 * </p>
 *
 * @param uri 资源 URI（唯一标识，如 {@code file:///path/to/file}、{@code github://repo/issue/1}）
 * @param name 资源名称（人类可读，由 server 提供）
 * @param title 资源标题（可选，对齐 MCP 2025-06-18 新增字段；可 null）
 * @param description 资源描述（可选，可 null）
 * @param mimeType MIME 类型（可选，如 {@code text/plain}、{@code application/json}；可 null）
 * @param serverName 资源所属 MCP server 名（聚合模式下标识来源，禁止 null）
 */
public record McpResourceInfo(String uri, String name, String title, String description, String mimeType,
		String serverName) {
}
