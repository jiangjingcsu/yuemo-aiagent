package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * mcp 段配置变更事件（enabled/defaultTimeoutMs/defaultInitTimeoutMs/oauth 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.MCP, ...)} 发布。listener 对
 * enabled 做 diff： true→false 或 false→true 时调 {@code YuemoMcpClientManager.reload()}
 * 重连/断开所有 MCP server。
 * </p>
 *
 * <p>
 * 携带 previous/current 两份 McpSection 快照，消费者用 record equals 比较字段是否变化， 避免 Holder
 * 侵入式感知每个字段的副作用语义。
 * </p>
 *
 * @param previous 变更前的 mcp 段（可能为 null，如首次初始化）
 * @param current 变更后的 mcp 段
 * @param occurredAt 事件发生时间
 */
public record McpConfigChangedEvent(ChatSettings.McpSection previous, ChatSettings.McpSection current,
		Instant occurredAt) {
}
