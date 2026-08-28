package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * web 段配置变更事件（tools.web.search / tools.web.fetch 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.WEB, ...)} 发布。当前唯一消费者
 * {@code WebSearchProviderHealth} 监听本事件后重新探针 web 搜索 provider 可用性（searxng/bocha 等）， 让前端配置的
 * base-url/api-key 立即反映到可用性缓存，避免沿用启动时的旧探针结果（同款"配置变更后依赖层 残留旧缓存"问题）。
 * </p>
 *
 * <p>
 * 携带 previous/current 两份 web 段快照（位于 {@code tools().web()}），消费者用 record equals 比较字段
 * 是否变化，避免 Holder 侵入式感知每个字段的副作用语义。
 * </p>
 *
 * @param previous 变更前的 web 段（可能为 null）
 * @param current 变更后的 web 段
 * @param occurredAt 事件发生时间
 */
public record WebConfigChangedEvent(ToolConfigPort.Web previous, ToolConfigPort.Web current, Instant occurredAt) {
}
