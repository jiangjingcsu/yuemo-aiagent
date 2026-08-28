package com.yuemo.ai.chat.interfaces.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 切换会话 TTS 播报开关请求 DTO。
 *
 * @param enabled 是否启用本会话 TTS（必填）
 */
public record SwitchTtsEnabledRequest(@NotNull Boolean enabled) {
}