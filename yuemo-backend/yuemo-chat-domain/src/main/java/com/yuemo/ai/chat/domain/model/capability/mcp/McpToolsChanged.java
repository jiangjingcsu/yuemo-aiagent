package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.time.Instant;

/**
 * MCP 工具列表变更事件（领域事件，非 SessionEvent）。
 *
 * <p>
 * 当某个 MCP server 的工具列表发生变化（连接成功拉取工具 / 断开 / 重连 / 删除）时，由 {@code YuemoMcpClientManager}
 * 在状态变更点直接通过 {@code ApplicationEventPublisher} 发布此事件。 {@code McpApplicationService} 与
 * {@code YuemoMcpToolCallbackProvider} 各自通过 {@code @EventListener} 监听此事件，前者转发到 SSE
 * 总线推送给前端，后者失效工具回调缓存。
 * </p>
 *
 * <p>
 * ponytail: 当前<b>不监听</b> MCP server 运行时主动推送的 {@code notifications/tools/list_changed}—— 即
 * server 端动态增删工具后，本端不会自动感知，需用户手动 reconnect 或 reload。 若后续要支持运行时工具变更感知， 需新增一个监听 Spring AI
 * {@code McpToolsChangedEvent} 的 {@code @EventListener}，桥接为本领域事件即可。
 * </p>
 *
 * <p>
 * 与 {@code SessionEvent} 的区别：本事件是<b>全局</b>事件，不属于某个 session，不持久化到事件流； 仅通过 SSE 广播
 * {@code mcp.tools.changed} 通知前端刷新工具列表。因此不实现 {@code SessionEvent} 接口。
 * </p>
 *
 * @param serverName 发生变更的 MCP server 名称
 * @param timestamp 事件时间戳
 */
public record McpToolsChanged(String serverName, Instant timestamp) {
}
