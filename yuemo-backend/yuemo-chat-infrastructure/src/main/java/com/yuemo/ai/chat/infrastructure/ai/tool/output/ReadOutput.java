package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Read 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="read"} 判别，展示文件路径元信息（result
 * 字符串已包含文件内容）。
 * </p>
 *
 * @param filePath 读取的文件路径
 */
@JsonTypeName(ToolOutput.READ)
public record ReadOutput(String filePath) implements ToolOutput {
}
