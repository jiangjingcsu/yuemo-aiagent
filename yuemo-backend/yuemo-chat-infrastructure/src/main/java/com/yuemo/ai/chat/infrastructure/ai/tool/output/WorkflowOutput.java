package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * Workflow 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="workflow"} 判别，展示工作流运行 ID 与
 * 脚本路径。
 * </p>
 *
 * @param runId 工作流运行 ID（resume 请求时为 resumeFromRunId）
 * @param scriptPath 已解析的脚本文件路径（持久化失败时为 null）
 */
@JsonTypeName(ToolOutput.WORKFLOW)
public record WorkflowOutput(String runId, String scriptPath) implements ToolOutput {
}
