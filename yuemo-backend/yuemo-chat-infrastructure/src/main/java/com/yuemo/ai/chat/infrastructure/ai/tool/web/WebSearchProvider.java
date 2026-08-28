package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;

/**
 * 网络搜索 provider 抽象接口。
 * <p>
 * 屏蔽不同搜索 API（mega 聚合/博查/SearXNG）的请求构造与响应解析差异， 统一返回 {@link SearchResult} 列表。 新增 provider
 * 只需实现本接口并注册为 Spring Bean， 由 {@code WebSearchToolExecutor} 通过 {@link #name()} 索引并按三层降级链路
 * （SearXNG → Bocha → Mega）调用，无需改动工具代码。
 * </p>
 *
 * <p>
 * <b>健康检查</b>：{@link #ping()} 默认实现通过发起一次最小搜索请求验证可用性（无异常即健康）， 依赖外部服务的
 * provider（SearXNG/Bocha）建议覆盖为更轻量的 HTTP 可达性检查， 避免消耗搜索配额。 {@link WebSearchProviderHealth}
 * 周期调用 ping() 维护可用性缓存， 供 {@code WebSearchToolExecutor} 三层降级链路（SearXNG → Bocha → Mega）查询。
 * </p>
 */
public interface WebSearchProvider {

	/**
	 * provider 标识（供 {@code WebSearchToolExecutor} 按降级链路索引与
	 * {@code WebSearchProviderHealth} 探针对照）。
	 * @return provider
	 * 类型枚举（{@link WebSearchProviderType#SEARXNG}/{@link WebSearchProviderType#BOCHA}
	 * /{@link WebSearchProviderType#MEGA}）
	 */
	WebSearchProviderType name();

	/**
	 * 执行网络搜索。
	 * @param query 搜索查询词
	 * @param count 期望返回的结果数（provider 可能力所能及地接近此数量）
	 * @return 搜索结果列表（可能为空，不应为 null）
	 * @throws Exception 搜索失败时抛出，由 {@code WebSearchToolExecutor} 捕获并返回错误提示给 LLM
	 */
	List<SearchResult> search(String query, int count) throws Exception;

	/**
	 * 健康检查：探测 provider 当前是否可用。
	 * <p>
	 * 默认实现发起一次最小搜索请求（{@code search("ping", 1)}），无异常即视为健康； 依赖外部服务的 provider 建议覆盖为更轻量的 HTTP
	 * 可达性检查，避免消耗搜索配额或触发反爬。
	 * </p>
	 * <p>
	 * ponytail: 该方法应快速返回（建议 ≤ 5s），由 {@link WebSearchProviderHealth} 周期调用维护可用性缓存， 不阻塞
	 * {@code WebSearchToolExecutor} 主调用路径。抛任何异常均视为不可用。
	 * </p>
	 * @throws Exception provider 不可用时抛出
	 */
	default void ping() throws Exception {
		search("ping", 1);
	}

}
