package com.yuemo.ai.chat.interfaces.dto;

/**
 * 更新记忆请求 DTO。
 *
 * @param content 新内容（为 null 则不更新）
 * @param importance 新重要性（为 null 则不更新，范围 0.0~1.0）
 */
public record UpdateMemoryRequest(String content, Float importance) {
}