package com.yuemo.ai.chat.domain.model.capability.tool.fileread;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * FileRead 工具输入参数（对齐 Claude Code Read 协议）。
 *
 * @param file_path 文件路径（相对 cwd 或绝对路径，但必须在 Workspace 主目录子树内）
 * @param offset 起始行（1-based，offset=1 表示从第 1 行开始；不传默认 1，对齐 Claude Code/opencode）
 * @param limit 读取行数（&gt;0；不传默认 maxLines 配置值）
 * @param pages PDF 页码范围（如 "1-5"、"3"、"10-20"，仅对 PDF 文件生效，最大 20 页/请求）
 */
public record FileReadInput(String file_path, Integer offset, Integer limit, String pages) implements ToolInput {

}
