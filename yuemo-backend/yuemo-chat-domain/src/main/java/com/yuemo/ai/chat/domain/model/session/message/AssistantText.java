package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

import com.yuemo.ai.chat.domain.model.session.identity.TextId;

/**
 * 文本片段 —— assistant 消息中的文本内容块。
 *
 * @param id 文本片段 ID，"txt_" 前缀
 * @param text 文本内容
 */
@JsonTypeName(AssistantContent.TEXT)
public record AssistantText(TextId id, String text) implements AssistantContent {
}
