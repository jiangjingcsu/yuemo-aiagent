package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;

/**
 * 搜索引擎子引擎抽象（面向 {@link MegaSearchProvider} 聚合调用）。
 * <p>
 * 与 {@link WebSearchProvider} 的区别：{@code WebSearchProvider} 面向 {@code WebSearchTool}， 被
 * Tool 直接调用； {@code SearchEngine} 面向 {@code MegaSearchProvider}，作为多引擎聚合的子引擎， 不直接被 Tool
 * 调用。 两者签名一致但语义边界不同， 避免聚合器注入 {@code List<WebSearchProvider>} 时把自己也注入进去（循环依赖）。
 * </p>
 * <p>
 * 子引擎实现需自带反爬处理（User-Agent 伪装、验证码检测、错误分类）， 失败时抛出语义化异常，由 {@code MegaSearchProvider}
 * 捕获并记录到失败引擎列表，不中断其他引擎。
 * </p>
 */
public interface SearchEngine {

	/**
	 * 引擎标识（如 {@code "baidu"}、{@code "bing"}、{@code "sogou"}、{@code "so360"}）。
	 * <p>
	 * 用于聚类时标记结果来源引擎，以及失败时记录到 {@code engines_failed}。
	 * </p>
	 * @return 引擎名
	 */
	String name();

	/**
	 * 执行搜索，返回带 1-based rank 的结果列表。
	 * @param query 搜索查询词
	 * @param count 期望返回的结果数（引擎能力范围内尽量接近）
	 * @return 搜索结果列表（{@link SearchResult#rank()} 必须是 1-based 顺序 rank，不可为 null）
	 * @throws Exception 搜索失败时抛出（验证码/封锁/超时等），由聚合器捕获
	 */
	List<SearchResult> search(String query, int count) throws Exception;

}
