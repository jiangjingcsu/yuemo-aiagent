package com.yuemo.ai.chat.domain.model.session.message;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.model.session.event.ToolStructuredOutput;

/**
 * 工具执行失败状态。
 * <p>
 * input 已上移到 {@link AssistantTool} 顶层（调用快照不随状态变化），此处携带错误信息。
 * </p>
 *
 * <p>
 * <b>已移除字段</b>：{@code result}（旧版本存"给 LLM 的错误文本"，与 {@code error.message} 重复，已删除）。
 * </p>
 */
@JsonTypeName(ToolState.ERROR)
public record ToolStateError(List<ToolContent> content, ToolStructuredOutput structured,
		ErrorInfo error) implements ToolState {
}
