package com.yuemo.ai.chat.domain.model.session.event;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.message.ToolContent;

/**
 * 工具执行成功结果（ToolSuccess 的成功 payload 值对象）。
 *
 * <p>
 * 封装工具成功时的三类输出，从 {@code ToolSuccess} 事件字段抽取聚合而成：
 * </p>
 * <ul>
 * <li>{@code structured} —— 给前端展示的结构化数据（如搜索结果数组），可 null（纯文本兜底场景）。 类型为
 * {@link ToolStructuredOutput}，让 Jackson 3.x 通过接口上的
 * {@link com.fasterxml.jackson.annotation.JsonTypeInfo} 注入 {@code kind}
 * 判别字段，确保前端能识别工具类型。<b>反序列化容错</b>：旧 jsonl 中 structured 无 kind 字段时，由
 * {@link UnknownToolStructuredOutput} 兜底反序列化（通过 @JsonTypeInfo 的 defaultImpl 配置）</li>
 * <li>{@code content} —— 给 LLM 回流的文本/文件内容块列表（{@link ToolContent}），可能含 ToolOutputStore
 * 外置后的预览 + marker</li>
 * <li>{@code outputPaths} —— 外置文件路径列表（content 超阈值时由 ToolOutputStore 写入），空列表表示未外置</li>
 * </ul>
 *
 * <p>
 * 失败时由独立的 {@link ToolFailed} 事件承载，不构造本对象。
 * </p>
 *
 * @param structured 结构化结果数据，可 null
 * @param content 给 LLM 的可读内容块列表
 * @param outputPaths 外置文件路径列表，空列表表示未外置
 */
public record ToolResult(ToolStructuredOutput structured, List<ToolContent> content, List<String> outputPaths) {

	public ToolResult {
		// structured 按 Javadoc 允许 null（纯文本兜底场景）
		content = EventValidations.requireNonNullList(content, "content");
		outputPaths = EventValidations.requireNonNullList(outputPaths, "outputPaths");
	}
}
