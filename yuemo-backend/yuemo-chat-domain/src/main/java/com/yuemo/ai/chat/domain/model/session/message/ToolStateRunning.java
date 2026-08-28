package com.yuemo.ai.chat.domain.model.session.message;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 工具执行中状态。
 * <p>
 * input 已上移到 {@link AssistantTool} 顶层（调用快照不随状态变化），此处仅保留执行中可能产生的中间 content。structured 在
 * running 态恒为 null（onToolStart 时尚无结构化结果）。
 * </p>
 */
@JsonTypeName(ToolState.RUNNING)
public record ToolStateRunning(Object structured, List<ToolContent> content) implements ToolState {
}
