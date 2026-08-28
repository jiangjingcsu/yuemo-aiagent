package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import jakarta.validation.constraints.NotNull;

/**
 * 切换权限模式请求 DTO。
 *
 * @param permissionMode 新的权限模式（必填）。Jackson 通过 PermissionMode.fromCode 反序列化，未知 code 抛 400
 */
public record SwitchPermissionModeRequest(@NotNull PermissionMode permissionMode) {
}
