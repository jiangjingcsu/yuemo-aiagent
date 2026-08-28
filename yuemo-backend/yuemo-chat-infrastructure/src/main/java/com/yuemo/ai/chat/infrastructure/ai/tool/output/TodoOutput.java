package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.model.configuration.TodoItem;

/**
 * TodoWrite 工具结构化输出（前端时间线 + TodoPanel 渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="todo"} 判别，从 {@link #todos} 提取
 * 任务列表供 TodoPanel 渲染。
 * </p>
 *
 * @param todos 完整任务列表
 */
@JsonTypeName(ToolOutput.TODO)
public record TodoOutput(List<TodoItem> todos) implements ToolOutput {
}
