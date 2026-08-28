package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * 对象存储配置变更事件（provider/providers 变化）。
 *
 * <p>
 * 由 {@code ObjectStorageSettingsLoader.patchAndSave(...)} 发布。listener 调
 * {@code ObjectStorageRegistry.reload()} 重建 ObjectStoragePort 实例，让新配置立即生效。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record ObjectStorageConfigChangedEvent(Instant occurredAt) {
}
