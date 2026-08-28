package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * TTS 配置变更事件（enabled/defaultProvider/providers 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.TTS, ...)} 发布。listener 调
 * {@code TtsProviderRegistry.reload()} 重建所有 TtsProvider 实例，让新配置立即生效。
 * </p>
 *
 * <p>
 * TTS 段不走 yml 合并（providers/defaultProvider 无 yml 默认值），故本事件不携带 previous/current
 * 快照，listener 内部基于 {@code TtsSettingsProvider.load()} 重新读取覆盖项即可。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record TtsConfigChangedEvent(Instant occurredAt) {
}
