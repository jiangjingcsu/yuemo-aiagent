package com.yuemo.ai.chat.domain.model.capability.mcp;

/**
 * MCP 资源模板值对象（领域用，不依赖 Spring AI / MCP SDK 类型）。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager.listResourceTemplates(serverName)} 返回， 供内置工具
 * {@code list_mcp_resource_templates} 注入 LLM 工具列表使用。 与 MCP SDK 的
 * {@code McpSchema.ResourceTemplate} 解耦——后者仅在 infrastructure 层使用。
 * </p>
 *
 * <p>
 * 资源模板（Resource Template）是带 URI 模板参数的资源描述， 如
 * {@code github://repo/{owner}/{repo}/issue/{number}}， LLM 可基于模板构造具体 URI 后调
 * {@code read_mcp_resource} 读取。对齐 MCP 协议 2025-06-18 版本。
 * </p>
 *
 * <p>
 * {@code serverName} 为本值对象附加字段（非 MCP 协议原生字段），用于在聚合模式（多个 server 模板合并展示） 下标识每条模板来源
 * server，避免 LLM 在 {@code read_mcp_resource} 调用时丢失 serverName 上下文。
 * </p>
 *
 * @param uriTemplate URI 模板（RFC 6570 格式，如
 * {@code github://repo/{owner}/{repo}/issue/{number}}）
 * @param name 模板名称（人类可读）
 * @param title 模板标题（可选，对齐 MCP 2025-06-18 新增字段；可 null）
 * @param description 模板描述（可选，可 null）
 * @param mimeType MIME 类型（可选，可 null）
 * @param serverName 模板所属 MCP server 名（聚合模式下标识来源，禁止 null）
 */
public record McpResourceTemplate(String uriTemplate, String name, String title, String description, String mimeType,
		String serverName) {
}
