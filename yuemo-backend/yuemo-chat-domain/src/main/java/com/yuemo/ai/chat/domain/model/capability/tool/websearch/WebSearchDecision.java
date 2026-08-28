package com.yuemo.ai.chat.domain.model.capability.tool.websearch;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * WebSearch 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link WebSearchToolPolicy#decide} 在领域校验通过后返回，{@code WebSearchToolExecutor} 消费
 * {@link SearchWeb} 子类型调用搜索 provider。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：WebSearch 仅有单一执行路径（调 provider 搜索），单 record 子类型即可。 保留 sealed + permits
 * 形态与 FileRead/FileWrite 风格统一，未来若新增分支（如缓存命中直接返回）扩展 permits 即可。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code query}/{@code count}/{@code freshness}，供执行器调用 provider 与构造
 * {@code WebSearchOutput} 时使用，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface WebSearchDecision extends Decision permits WebSearchDecision.SearchWeb {

	/**
	 * 执行网络搜索决策。
	 *
	 * @param query 搜索查询词（非空，已通过领域校验）
	 * @param count 期望返回结果数（0 表示用配置默认值；1-20 表示显式指定，已通过范围校验）
	 * @param freshness 时效性过滤（null/空白表示不限制；非空时已通过格式校验）
	 */
	record SearchWeb(String query, int count, String freshness) implements WebSearchDecision {
	}

}
