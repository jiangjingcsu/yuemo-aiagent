package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Write 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="write"} 判别后做代码高亮展示。
 * </p>
 *
 * @param filePath 文件路径（LLM 调用时的原始入参回显，可能是相对 cwd 或绝对路径）
 * @param content 推送到前端的内容（大文件已截断，仅含前 N 行）
 * @param chars 实际写入文件的字符总数（不受截断影响）
 * @param truncated content 是否被截断（true 时前端需提示已截断）
 * @param fileChangeDiff 文件变更 diff（前端消息末尾「N 个文件已更改」汇总区用；新建文件 status=added，覆盖已有文件
 * status=modified）
 */
@JsonTypeName(ToolOutput.WRITE)
public record WriteOutput(String filePath, String content, Integer chars, Boolean truncated,
		FileChangeDiff fileChangeDiff) implements ToolOutput {
}
