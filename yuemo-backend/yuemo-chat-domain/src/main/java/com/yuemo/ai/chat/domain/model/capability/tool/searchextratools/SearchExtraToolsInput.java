package com.yuemo.ai.chat.domain.model.capability.tool.searchextratools;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * SearchExtraTools 工具输入参数（对齐 claude-code 隐藏工具两步工作流第一步）。
 * <p>
 * 隐藏工具功能开启时，LLM 用它发现延迟工具。当前仅支持 {@code select:name1,name2,...} 精确选择（YAGNI，后续按需扩展
 * discover:/keyword）。
 * </p>
 *
 * @param query 查询串（如 {@code select:mcp__slack__send_message}）
 */
public record SearchExtraToolsInput(String query) implements ToolInput {

}