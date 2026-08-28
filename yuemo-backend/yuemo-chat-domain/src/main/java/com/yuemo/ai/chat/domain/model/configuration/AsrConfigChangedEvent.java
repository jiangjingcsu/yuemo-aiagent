package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * ASR 配置变更事件（enabled/defaultModel/providers 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.ASR, ...)} 发布。listener 调
 * {@code AsrProviderRegistry.reload()} 重建所有 AsrProvider 实例，让新配置立即生效。
 * </p>
 *
 * <p>
 * ASR 段不走 yml 合并（providers/defaultModel 无 yml 默认值），故本事件不携带 previous/current 快照，listener
 * 内部基于 {@code AsrSettingsProvider.load()} 重新读取覆盖项即可。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record AsrConfigChangedEvent(Instant occurredAt) {
}