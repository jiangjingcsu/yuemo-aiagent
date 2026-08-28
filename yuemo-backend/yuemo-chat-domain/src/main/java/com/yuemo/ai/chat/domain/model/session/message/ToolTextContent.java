package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 工具文本内容。
 *
 * @param text 文本内容
 */
@JsonTypeName(ToolContent.TEXT)
public record ToolTextContent(String text) implements ToolContent {
}
