package com.yuemo.ai.chat.domain.model.capability.tool.fileedit;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * FileEdit 工具输入参数（对齐 Claude Code Edit 协议）。
 *
 * @param file_path 文件路径（相对 cwd 或绝对路径，但必须在 Workspace 主目录子树内）
 * @param old_string 要替换的精确文本（不能为空，创建文件请用 Write 工具）
 * @param new_string 替换后的文本（必须与 old_string 不同）
 * @param replace_all 是否替换所有匹配（可选，默认 false 要求 old_string 唯一）
 */
public record FileEditInput(String file_path, String old_string, String new_string,
		Boolean replace_all) implements ToolInput {

}
