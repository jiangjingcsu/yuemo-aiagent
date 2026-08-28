package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;

/**
 * 权限询问回复请求 DTO。
 *
 * <p>
 * 前端收到 {@code session.next.permission.asked} SSE 事件后展示权限确认对话框， 用户选择后调用 {@code POST
 * /api/session/{id}/permission/{askId}/resolve} 端点提交此请求体。
 * </p>
 *
 * @param decision 用户决策（allow 或 deny）
 * @param remember 是否记住决策（true=用户选择"始终允许/始终拒绝"，未来可用于更新权限规则缓存）
 */
public record PermissionResolveRequest(PermissionEffect decision, boolean remember) {
}
