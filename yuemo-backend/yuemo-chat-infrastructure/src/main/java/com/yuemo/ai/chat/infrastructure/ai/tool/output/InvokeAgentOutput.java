package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Agent 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="agent"} 判别，从
 * {@link #childSessionId} 加载子 session turns 渲染 SubagentPart。
 * </p>
 *
 * @param childSessionId 子会话 ID，供前端异步加载子 session turns
 * @param agentName 子 Agent 类型名
 */
@JsonTypeName(ToolOutput.AGENT)
public record InvokeAgentOutput(String childSessionId, String agentName) implements ToolOutput {
}
