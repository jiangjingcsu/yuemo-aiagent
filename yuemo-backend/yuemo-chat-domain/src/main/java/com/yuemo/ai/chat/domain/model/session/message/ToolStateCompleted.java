package com.yuemo.ai.chat.domain.model.session.message;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;

/**
 * 工具执行成功状态。
 * <p>
 * input 已上移到 {@link AssistantTool} 顶层（调用快照不随状态变化），此处携带 content + structured + 可能的外置文件路径。
 * </p>
 *
 * <p>
 * <b>已移除字段</b>：{@code result}（旧版本存"给 LLM 的截断文本"，与 structured/content 重复，已删除）。 LLM 拿到的文本 由
 * {@link com.yuemo.ai.chat.domain.model.chatcontext.MessageStore} 从 content 拼接，content
 * 为空时序列化 structured。
 * </p>
 *
 * <p>
 * <b>structured 字段类型</b>：声明为 {@link ToolStructuredOutput} 接口而非 {@link Object}， 让 Jackson
 * 3.x 通过接口上的 {@link com.fasterxml.jackson.annotation.JsonTypeInfo @JsonTypeInfo} 注解注入
 * {@code kind} 判别字段。此前声明为 {@link Object} 导致 Jackson 不应用子类型注解，{@code kind} 字段丢失，
 * 前端历史回放时无法识别 Agent 工具的 childSessionId（与 {@code ToolResult.structured} 同一问题，详见其注释）。
 * </p>
 */
@JsonTypeName(ToolState.COMPLETED)
public record ToolStateCompleted(List<ToolContent> content, List<String> outputPaths,
		ToolStructuredOutput structured) implements ToolState {
}
