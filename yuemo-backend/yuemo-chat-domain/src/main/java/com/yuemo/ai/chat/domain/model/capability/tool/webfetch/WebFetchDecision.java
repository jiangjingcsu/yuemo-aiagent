package com.yuemo.ai.chat.domain.model.capability.tool.webfetch;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * WebFetch 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link WebFetchToolPolicy#decide} 在领域校验通过后返回，{@code WebFetchToolExecutor} 消费
 * {@link FetchUrl} 子类型执行 HTTP 抓取与格式转换。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：WebFetch 仅有单一执行路径（HTTP GET + 格式转换），单 record 子类型即可。 保留 sealed + permits
 * 形态与 FileRead/FileWrite 风格统一，未来若新增分支（如 POST 请求）扩展 permits 即可。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code url}/{@code format}/{@code timeout}，供执行器构造 HTTP 请求与
 * {@code WebFetchOutput} 时使用，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface WebFetchDecision extends Decision permits WebFetchDecision.FetchUrl {

	/**
	 * 执行网页抓取决策。
	 *
	 * @param url 已通过协议校验的目标 URL（http/https，非空）
	 * @param format 输出格式（已小写归一化；非空，值为 markdown/text/html 之一）
	 * @param timeout 单次请求超时（毫秒；null 表示用配置默认值）
	 * @param filter 内容过滤策略（已小写归一化；非空，值为 none/pruning/bm25 之一，Policy 保证）
	 * @param query 过滤查询词（可为 null/空白；bm25 策略缺失时用页面元数据兜底）
	 */
	record FetchUrl(String url, String format, Integer timeout, String filter,
			String query) implements WebFetchDecision {
	}

}
