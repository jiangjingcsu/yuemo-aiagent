package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * 模型配置变更事件（providers/defaultModel/defaultAgent 任一变化）。
 *
 * <p>
 * 由 {@code BusinessConfigHolder.patchSegment(ConfigSegment.MODEL, ...)} 发布。listener 调
 * {@code ChatModelRegistry.reload()} 重建所有 ChatModel/ChatClient，让
 * providers/defaultModel/defaultAgent 新配置立即生效。
 * </p>
 *
 * <p>
 * model 段不走 yml 合并（providers/defaultModel/defaultAgent 无 yml 默认值），故本事件不携带
 * previous/current 快照， listener 内部基于 {@code ChatSettingsProvider.load()} 重新读取覆盖项即可。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record ModelConfigChangedEvent(Instant occurredAt) {
}
