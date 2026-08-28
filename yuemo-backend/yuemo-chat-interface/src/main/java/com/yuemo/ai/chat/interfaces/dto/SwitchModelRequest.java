package com.yuemo.ai.chat.interfaces.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 切换模型请求 DTO（session 级 model 变更）。
 *
 * <p>
 * 模型是 session 属性，由前端修改 session meta 一次发送一次（不走 per-turn prompt 覆盖）。
 * </p>
 *
 * @param provider 模型提供商（必填）
 * @param model 模型名称（必填）
 */
public record SwitchModelRequest(@NotBlank String provider, @NotBlank String model) {
}