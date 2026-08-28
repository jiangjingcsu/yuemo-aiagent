package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * chat 段 compat compatibility（外部工具兼容开关）变更事件。
 *
 * <p>
 * 当 {@code chat.compatibility.trae/claudeCode/codex} 任一开关通过 PATCH 修改并保存后，由
 * {@code BusinessConfigHolder.patchSegment(ChatConfigChangedEvent 同源路径)} 在发布
 * {@link ChatConfigChangedEvent} 的同时、对 compatibility 子段做 diff，变化时额外发布本事件。
 * </p>
 *
 * <p>
 * 四个内容 Loader（skill/agent/rules/yuemo.md）监听本事件：由于这些 Loader 对外部兼容目录
 * （{@code .trae/}、{@code .claude/}）的读取完全由这三个开关控制，仅当开关本身变化时才需要清缓存重扫—— 其它 chat
 * 子段（ask/compaction/llmHttp 等）变化不应触发它们 reload，避免「改一个无关配置引发全量重载」。 这正对齐
 * {@link McpConfigChangedEvent}/MCP reload 的「段级事件 + 监听方自判」样板，把耦合从 整快照 事件（已废弃的
 * {@code SettingsChangedEvent}）收窄到字段级。
 * </p>
 *
 * @param previous 变更前的 compatibility 子段（可能为 null，如首次初始化）
 * @param current 变更后的 compatibility 子段
 * @param occurredAt 事件发生时间
 */
public record CompatibilityChangedEvent(ChatSettings.Compatibility previous, ChatSettings.Compatibility current,
		Instant occurredAt) {
}