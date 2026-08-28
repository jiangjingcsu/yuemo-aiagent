package com.yuemo.ai.chat.domain.model.capability.mcp;

/**
 * MCP 资源内容值对象（领域用，不依赖 Spring AI / MCP SDK 类型）。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager.readResource(serverName, uri)} 返回， 供内置工具
 * {@code read_mcp_resource} 把资源内容回喂 LLM 使用。 与 MCP SDK 的
 * {@code McpSchema.ReadResourceResult} 解耦——后者仅在 infrastructure 层使用。
 * </p>
 *
 * <p>
 * <b>text 与 blob 互斥</b>：MCP 协议规定资源内容要么是文本（{@code TextResourceContents}） 要么是二进制
 * base64（{@code BlobResourceContents}），不会同时存在。 本值对象用两个 nullable 字段表达，由调用方按非 null
 * 字段决定如何处理（文本直接喂 LLM，二进制可保存为附件）。
 * </p>
 *
 * <p>
 * ponytail: 不用 sealed interface + TextContent/BlobContent 子类型—— record + 两个 nullable
 * 字段更简洁，调用方一次 if 判断即可。天花板：未来若需要区分文本/二进制做差异化渲染， 可重构为 sealed interface；当前 LLM
 * 工具调用场景下文本为主，二进制罕见。
 * </p>
 *
 * @param uri 资源 URI（与请求的 uri 一致，回显用于上下文）
 * @param mimeType MIME 类型（可选，server 可能不返回；可 null）
 * @param text 文本内容（文本资源时非 null，二进制资源时为 null）
 * @param blob 二进制内容的 base64 编码（二进制资源时非 null，文本资源时为 null）
 */
public record McpResourceContent(String uri, String mimeType, String text, String blob) {
}
