package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * chat 段配置变更事件（ask/compaction/llmHttp/retry/turn/todo/debug/sse/event/prompt 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.CHAT, ...)} 发布。listener 对
 * llmHttp 子段做 diff：
 * </p>
 * <ul>
 * <li>chunkTimeoutMs 变化 → advisor 热更新（无需重建 ChatModel）</li>
 * <li>其他超时项变化 → ChatModel 重建</li>
 * </ul>
 *
 * <p>
 * 携带 previous/current 两份 ChatSection 快照，消费者用 record equals 比较字段是否变化， 避免 Holder
 * 侵入式感知每个字段的副作用语义。
 * </p>
 *
 * @param previous 变更前的 chat 段（可能为 null，如首次初始化）
 * @param current 变更后的 chat 段
 * @param occurredAt 事件发生时间
 */
public record ChatConfigChangedEvent(ChatSettings.ChatSection previous, ChatSettings.ChatSection current,
		Instant occurredAt) {
}
