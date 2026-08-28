package com.yuemo.ai.chat.domain.model.session.message;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 工具调用内容块 —— 包含完整生命周期（input→result）。
 * <p>
 * 工具调用的状态演进（pending→running→completed/error）统一在 state 字段中表达， 不再分离 tool_use 和 tool_result
 * 为独立内容块。
 * </p>
 * <p>
 * <b>input 字段位置</b>：调用入参放在 AssistantTool 顶层而非 ToolState 三态中，因为 input 是「调用时的快照」， 生命周期与
 * AssistantTool 一致，不应随状态机变化重复存储。ToolStateRunning/Completed/Error 不再持有 input。
 * </p>
 *
 * @param id 工具调用 ID，"cal_" 前缀
 * @param name 工具名
 * @param provider 提供商，可 null
 * @param input 工具调用入参（来自 ToolStarted 事件，调用快照）
 * @param state 当前状态（pending/running/completed/error）
 * @param createdAt 创建时间
 * @param ranAt 开始执行时间，可 null
 * @param completedAt 完成时间，可 null
 * @param prunedAt 被裁剪时间（如 compaction 后），可 null
 */
@JsonTypeName(AssistantContent.TOOL)
public record AssistantTool(String id, String name, String provider, Map<String, Object> input, ToolState state,
		Instant createdAt, Instant ranAt, Instant completedAt, Instant prunedAt) implements AssistantContent {
}
