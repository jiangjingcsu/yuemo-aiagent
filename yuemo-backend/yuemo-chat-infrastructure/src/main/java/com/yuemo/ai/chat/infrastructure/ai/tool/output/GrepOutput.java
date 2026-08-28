package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Grep 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="grep"} 判别，渲染匹配文件列表。
 * </p>
 *
 * @param pattern 搜索正则
 * @param files 匹配的文件路径列表（去重）
 */
@JsonTypeName(ToolOutput.GREP)
public record GrepOutput(String pattern, List<String> files) implements ToolOutput {
}
