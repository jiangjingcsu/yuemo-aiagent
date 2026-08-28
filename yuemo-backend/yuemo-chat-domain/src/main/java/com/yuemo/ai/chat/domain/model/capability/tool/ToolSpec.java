package com.yuemo.ai.chat.domain.model.capability.tool;

/**
 * 工具定义值对象（聚合根的固有状态）。
 * <p>
 * 封装从外部文件加载的工具元信息：描述文本（供 LLM 理解用途）与输入 Schema（JSON Schema 字符串，供 LLM 构造调用参数）。 由基础设施层的
 * {@code ToolAssembler} 从 classpath 文件（{@code tools/{toolName}/description.md} 与
 * {@code tools/{toolName}/inputschema.json}）加载原始数据后翻译构造， 经领域工厂方法注入到工具聚合根。
 * </p>
 *
 * <p>
 * <b>不包含工具名</b>：工具名是工具的身份标识，由 {@link Tool#toolName()} 编译期常量提供（单一来源）。
 * 文件目录名仅用于定位文件（{@code tools/{toolName}/}），不作为状态存储——否则与 {@code toolName()} 重复。
 * </p>
 *
 * <p>
 * <b>不变量</b>（构造时校验，失败抛 {@link IllegalArgumentException}）：
 * </p>
 * <ul>
 * <li>{@code descriptionText} 非空非 blank（描述文件缺失即配置错误，fail-fast）</li>
 * <li>{@code inputSchemaJson} 非空非 blank（Schema 文件缺失即配置错误，fail-fast）</li>
 * </ul>
 *
 * <p>
 * <b>分层归属</b>：本值对象属于领域层，不含任何文件 IO 或 JSON 解析逻辑。 领域只接受「已准备好的数据」并校验合法性，
 * 数据来源（文件/数据库/API）由基础设施仓储隔离。
 * </p>
 *
 * @param descriptionText 工具描述文本（markdown，来自 .md 文件）
 * @param inputSchemaJson 输入 Schema JSON 字符串（来自 .json 文件）
 */
public record ToolSpec(String descriptionText, String inputSchemaJson) {

	public ToolSpec {
		if (descriptionText == null || descriptionText.isBlank()) {
			throw new IllegalArgumentException("工具描述不能为空（description.md 缺失？）");
		}
		if (inputSchemaJson == null || inputSchemaJson.isBlank()) {
			throw new IllegalArgumentException("输入 Schema 不能为空（inputschema.json 缺失？）");
		}
	}

}
