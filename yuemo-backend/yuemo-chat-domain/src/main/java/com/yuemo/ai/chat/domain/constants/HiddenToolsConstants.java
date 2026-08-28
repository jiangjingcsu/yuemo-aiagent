package com.yuemo.ai.chat.domain.constants;

/**
 * 隐藏工具两步工作流协议常量。
 * <p>
 * 集中存放 SearchExtraTools + ExecuteExtraTool 两步工作流涉及的协议字符串常量， 消除各层代码中的重复硬编码。参数名需与
 * {@code inputSchema.json} 中的 JSON key 一致。
 * </p>
 *
 * <p>
 * 工具名（{@code "SearchExtraTools"}/{@code "ExecuteExtraTool"}）不在此定义， 统一通过
 * {@link com.yuemo.ai.chat.domain.enums.ToolType} 枚举的 {@code toolName()} 访问。
 * </p>
 */
public final class HiddenToolsConstants {

	/** select: 前缀（精确选择工具名并返回目标工具完整 schema，供 LLM 按参数正确构造 params） */
	public static final String SELECT_PREFIX = "select:";

	/** 目标工具名参数 key（与 ExecuteExtraTool inputSchema 的 JSON key 一致） */
	public static final String PARAM_TOOL_NAME = "tool_name";

	/** 目标工具参数 key（与 ExecuteExtraTool inputSchema 的 JSON key 一致） */
	public static final String PARAM_PARAMS = "params";

	/** 查询串参数 key（与 SearchExtraTools inputSchema 的 JSON key 一致） */
	public static final String PARAM_QUERY = "query";

	/** 提示词中隐藏工具列表的标记 tag */
	public static final String DEFERRED_TOOLS_PROMPT_TAG = "<available-deferred-tools>";

	private HiddenToolsConstants() {
		// 防止实例化
	}

}