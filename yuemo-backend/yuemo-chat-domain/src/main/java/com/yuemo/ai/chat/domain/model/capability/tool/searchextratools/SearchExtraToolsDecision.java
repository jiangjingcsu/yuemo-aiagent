package com.yuemo.ai.chat.domain.model.capability.tool.searchextratools;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * SearchExtraTools 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link SearchExtraToolsToolPolicy#decide}
 * 校验通过后返回，{@code SearchExtraToolsToolExecutor} 消费 {@link SearchTools} 子类型执行工具发现。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 rawQuery（LLM 原始查询串），执行器据此解析要查询的工具名，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface SearchExtraToolsDecision extends Decision permits SearchExtraToolsDecision.SearchTools {

	/**
	 * 工具发现决策。
	 *
	 * @param rawQuery LLM 原始查询串（如 {@code select:mcp__slack__send_message}）
	 */
	record SearchTools(String rawQuery) implements SearchExtraToolsDecision {

		/**
		 * Compact 构造器：校验查询串非空。
		 * @param rawQuery 查询串
		 * @throws IllegalArgumentException 查询串为 null 或空白时抛出
		 */
		public SearchTools {
			if (rawQuery == null || rawQuery.isBlank()) {
				throw new IllegalArgumentException("查询串不能为空");
			}
		}
	}

}