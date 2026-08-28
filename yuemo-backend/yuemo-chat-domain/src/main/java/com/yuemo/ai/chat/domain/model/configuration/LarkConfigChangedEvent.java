package com.yuemo.ai.chat.domain.model.configuration;

import java.time.Instant;

/**
 * 飞书通道配置变更事件（enabled/appId/白名单等任一字段变化）。
 * <p>
 * 由 {@code LarkConfigSettingsLoader.patchAndSave(...)} 发布。listener 调
 * {@code LarkChannelService.reconfigure()}：enabled 从关到开时启动传输、从开到关时停止，其余值在后续处理中
 * 动态读取最新配置生效。
 * </p>
 *
 * @param occurredAt 事件发生时间
 */
public record LarkConfigChangedEvent(Instant occurredAt) {
}