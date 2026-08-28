package com.yuemo.ai.chat.domain.model.capability.tool.executeextratool;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * ExecuteExtraTool 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link ExecuteExtraToolToolPolicy#decide}
 * 校验通过后返回，{@code ExecuteExtraToolToolExecutor} 消费 {@link ExecuteTool} 子类型执行中转调用。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 toolName + params（LLM 原始输入），执行器据此查找目标工具并委托执行，无需回溯
 * {@code ToolCallRequest}。
 * </p>
 */
public sealed interface ExecuteExtraToolDecision extends Decision permits ExecuteExtraToolDecision.ExecuteTool {

	/**
	 * 中转执行决策。
	 *
	 * @param toolName 目标工具名
	 * @param params 要传给目标工具的参数 Map（可为空 Map）
	 */
	record ExecuteTool(String toolName, Map<String, Object> params) implements ExecuteExtraToolDecision {

		/**
		 * Compact 构造器：校验工具名非空，params 归一化为不可变空 Map 兜底。
		 * @param toolName 目标工具名
		 * @param params 目标工具参数（可为 null，归一化为空 Map）
		 * @throws IllegalArgumentException 工具名为 null 或空白时抛出
		 */
		public ExecuteTool {
			if (toolName == null || toolName.isBlank()) {
				throw new IllegalArgumentException("目标工具名不能为空");
			}
			params = (params == null) ? Map.of() : params;
		}
	}

}