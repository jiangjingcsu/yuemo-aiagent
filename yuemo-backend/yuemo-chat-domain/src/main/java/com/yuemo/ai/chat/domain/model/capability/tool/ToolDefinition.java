package com.yuemo.ai.chat.domain.model.capability.tool;

/**
 * 工具定义值对象（name + description + inputSchema）。
 * <p>
 * 描述一次 LLM 调用中暴露给模型的工具规格（对齐 OpenAI/Anthropic 的 {@code tools} 参数项）。 纯数据、无 Spring AI
 * 框架类型，由基础设施层从 {@code ToolCallback.getToolDefinition()} 提取后注入 {@code ToolStore}。
 * </p>
 *
 * <p>
 * <b>与 {@link ToolSpec}/{@link Tool} 的关系</b>：{@link ToolSpec} 是聚合根固有状态（不含工具名），
 * {@link Tool} 编译期常量提供工具名。本值对象是"工具名 + 描述 + schema"的扁平快照， 供上下文容器（ChatContext 的
 * ToolStore）持有，用于上下文完整性展示与工具 token 预算估算。
 * </p>
 *
 * @param name 工具名（LLM 调用时的函数名）
 * @param description 工具描述（供 LLM 理解用途）
 * @param inputSchema 输入 Schema JSON 字符串（供 LLM 构造调用参数）
 */
public record ToolDefinition(String name, String description, String inputSchema) {

	public ToolDefinition {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("工具名不能为空");
		}
		description = description == null ? "" : description;
		inputSchema = inputSchema == null ? "" : inputSchema;
	}

	/**
	 * 拼接为可估算 token 的文本（name + description + inputSchema，供 token 预算估算）。
	 * @return 工具定义的文本表示
	 */
	public String toEstimableText() {
		return "name: " + name + "\ndescription: " + description + "\ninputSchema: " + inputSchema;
	}

}