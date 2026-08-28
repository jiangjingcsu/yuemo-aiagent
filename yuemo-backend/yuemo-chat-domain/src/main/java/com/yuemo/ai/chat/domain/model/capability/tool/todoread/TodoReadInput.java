package com.yuemo.ai.chat.domain.model.capability.tool.todoread;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * TodoRead 工具输入参数（无参数只读工具）。
 *
 * <p>
 * TodoRead 用于读取当前会话上次 {@code TodoWrite} 写入的任务清单。典型场景：上下文压缩后 LLM
 * 丢失了之前的任务状态，调用本工具恢复对任务进度的认知。
 * </p>
 *
 * <p>
 * <b>无参数设计</b>：todos 文件按 session 隔离，执行器从
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest} 取 workspace +
 * sessionId 定位文件，无需 LLM 传参。
 * </p>
 */
public record TodoReadInput() implements ToolInput {

}
