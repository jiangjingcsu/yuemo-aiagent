package com.yuemo.ai.chat.domain.model.capability.tool.filewrite;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * FileWrite 工具输入参数（对齐 Claude Code Write 协议）。
 *
 * @param file_path 文件路径（相对 cwd 或绝对路径，但必须在 Workspace 主目录子树内）
 * @param content 文件内容（覆盖原内容；非 null）
 */
public record FileWriteInput(String file_path, String content) implements ToolInput {

}
