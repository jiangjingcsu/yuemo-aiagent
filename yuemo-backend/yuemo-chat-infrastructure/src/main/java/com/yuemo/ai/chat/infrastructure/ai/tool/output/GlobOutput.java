package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Glob 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="glob"} 判别，渲染文件列表。
 * </p>
 *
 * @param pattern glob 模式
 * @param files 匹配的相对路径列表
 */
@JsonTypeName(ToolOutput.GLOB)
public record GlobOutput(String pattern, List<String> files) implements ToolOutput {
}
