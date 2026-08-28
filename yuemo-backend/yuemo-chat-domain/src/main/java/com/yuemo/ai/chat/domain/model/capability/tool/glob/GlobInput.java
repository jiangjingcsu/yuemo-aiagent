package com.yuemo.ai.chat.domain.model.capability.tool.glob;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * Glob 工具输入参数（对齐 Claude Code Glob 协议）。
 *
 * @param pattern glob 模式（如 {@code **\/*.java}）
 * @param path 搜索目录（可选，相对 cwd，默认搜全项目）
 * @param limit 最大返回结果数（可选，默认不限制）
 */
public record GlobInput(String pattern, String path, Integer limit) implements ToolInput {

}
