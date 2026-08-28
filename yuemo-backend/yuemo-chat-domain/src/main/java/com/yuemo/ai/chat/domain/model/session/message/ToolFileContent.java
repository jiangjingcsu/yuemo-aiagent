package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 工具文件内容。
 *
 * @param name 文件名
 * @param source 文件来源路径
 */
@JsonTypeName(ToolContent.FILE)
public record ToolFileContent(String name, String source) implements ToolContent {
}
