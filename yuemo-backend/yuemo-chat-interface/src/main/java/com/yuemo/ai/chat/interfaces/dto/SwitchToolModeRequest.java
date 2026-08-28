package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import jakarta.validation.constraints.NotNull;

/**
 * 切换工具管理模式请求 DTO。
 *
 * @param toolMode 新的工具管理模式（必填，all/hidden/search）。Jackson 通过 ToolMode.fromCode 反序列化，未知
 * code 抛 400
 */
public record SwitchToolModeRequest(@NotNull ToolMode toolMode) {
}