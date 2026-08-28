package com.yuemo.ai.chat.domain.model.capability.tool.executeextratool;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * ExecuteExtraTool 工具输入参数（对齐 claude-code 隐藏工具两步工作流第二步）。
 * <p>
 * 隐藏工具功能开启时，LLM 用它中转调用延迟工具：在其中传 {@code toolName + params}， 内部委托目标工具 callback
 * 执行，绕过「未声明工具不能调用」的协议限制。
 * </p>
 *
 * @param tool_name 目标工具名（如 {@code mcp__slack__send_message}；与输入 schema 的 JSON key 保持一致， 供
 * Jackson 按字段名直接反序列化，勿改为驼峰）
 * @param params 要传给目标工具的参数 Map
 */
public record ExecuteExtraToolInput(String tool_name, Map<String, Object> params) implements ToolInput {

}