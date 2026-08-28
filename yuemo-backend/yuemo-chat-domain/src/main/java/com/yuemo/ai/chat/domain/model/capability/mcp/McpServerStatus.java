package com.yuemo.ai.chat.domain.model.capability.mcp;

import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;

/**
 * MCP server 运行时状态值对象。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager} 维护，反映单个 MCP server 当前的连接状态与工具拉取情况。 前端通过
 * {@code GET /api/mcp/servers} 拿到此列表，展示状态徽标与工具数。
 * </p>
 *
 * @param name server 名称（唯一标识，与 {@link McpServerConfig#name()} 一致）
 * @param status 连接状态
 * @param error 失败时的错误信息（仅 {@link McpConnectionStatus#FAILED} 时有值，其余为 null）
 * @param toolCount 已拉取的 MCP 工具数量（仅 {@link McpConnectionStatus#CONNECTED} 时 &gt; 0）
 */
public record McpServerStatus(String name, McpConnectionStatus status, String error, int toolCount) {
}
