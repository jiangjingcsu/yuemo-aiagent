package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Edit 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="edit"} 判别后渲染 diff 视图。
 * </p>
 *
 * @param filePath 文件路径（LLM 调用时的原始入参回显，可能是相对 cwd 或绝对路径）
 * @param oldString 原始文本
 * @param newString 替换后的文本
 * @param replaceAll 是否全部替换
 * @param matchCount 实际替换次数
 * @param fileChangeDiff 文件变更 diff（前端消息末尾「N 个文件已更改」汇总区用；用改前整份内容与改后内容行级对比得出）
 */
@JsonTypeName(ToolOutput.EDIT)
public record EditOutput(String filePath, String oldString, String newString, Boolean replaceAll, Integer matchCount,
		FileChangeDiff fileChangeDiff) implements ToolOutput {
}
