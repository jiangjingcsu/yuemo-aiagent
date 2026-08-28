package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * SearXNG 元搜索引擎 provider 实现。
 * <p>
 * SearXNG 是开源元搜索引擎，自身不爬网页，将查询分发到百度/Bing/DuckDuckGo 等 70+ 搜索引擎聚合结果。 完全免费、无
 * API key、无配额，需自部署（Docker 或本机 Python）。 端点: {@code GET http://host:port/search?format=json&q=...}，
 * 响应结构含 {@code results[]}，每条结果含 {@code title/url/content/engine} 字段。
 * </p>
 *
 * <p>
 * <b>部署提示</b>：SearXNG 默认未启用 JSON 输出，需在 {@code settings.yml} 中配置:
 * </p>
 * <pre>
 * search:
 *   formats: [html, json]
 * </pre>
 *
 * <p>
 * <b>反爬伪装</b>：复用 {@link UserAgentPool}，每次请求随机选 UA + 补全浏览器伪装头（Sec-Ch-Ua/Sec-Fetch-* 等）。
 * SearXNG 默认未启用 {@code server.limiter}，但部署方启用 botdetection 时裸 UA 会被拦。
 * </p>
 *
 * <p>
 * 调用流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count)"] --> B["URL 编码 query"]
 *     B --> C["构造 GET 请求 format=json"]
 *     C --> D["OkHttp 发送请求（无鉴权）"]
 *     D --> E["解析响应 results[]"]
 *     E --> F["映射为 SearchResult 列表"]
 *     F --> G["返回结果"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class SearXngSearchProvider extends RefreshableHttpClient implements WebSearchProvider {

	private final ToolConfigPort config;

	private final ObjectMapper objectMapper;

	/**
	 * 构造 SearXngSearchProvider。
	 * <p>
	 * ponytail: 独立持有 OkHttpClient 实例，与博查/LLM 的客户端隔离，避免单点故障扩散。 继承
	 * {@link RefreshableHttpClient} 复用 volatile + 双重检测重建 + @PreDestroy 资源清理模式。
	 * </p>
	 * @param config 工具配置端口（运行时读取 {@code yuemo.tools.web.search.*} 生效值，由
	 * BusinessConfigHolder 实现）
	 * @param objectMapper Jackson 3.x ObjectMapper（由 Spring 全局自动配置注入）
	 */
	public SearXngSearchProvider(ToolConfigPort config, ObjectMapper objectMapper) {
		this.config = config;
		this.objectMapper = objectMapper;
	}

	/**
	 * 获取当前生效的 OkHttpClient（timeoutMs 变化时由基类双重检测重建）。
	 * <p>
	 * 委托 {@link RefreshableHttpClient#currentHttpClient(int, int)}，每次从
	 * {@link ToolConfigPort} 实时读取 {@code search.timeoutMs} 与 {@code connectTimeoutCapMs}，
	 * 与 {@code BochaSearchProvider} 同模式。
	 * </p>
	 */
	private OkHttpClient currentHttpClient() {
		return currentHttpClient(config.web().search().timeoutMs(), config.web().search().connectTimeoutCapMs());
	}

	@Override
	public WebSearchProviderType name() {
		return WebSearchProviderType.SEARXNG;
	}

	@Override
	public List<SearchResult> search(String query, int count) throws Exception {
		ToolConfigPort.Web.Search.SearXng searxng = config.web().search().searxng();

		HttpUrl url = HttpUrl.parse(searxng.baseUrl());
		if (url == null) {
			throw new IllegalStateException("SearXNG base-url 配置无效: " + searxng.baseUrl());
		}
		HttpUrl fullUrl = url.newBuilder()
			.addPathSegment("search")
			.addQueryParameter("q", query)
			.addQueryParameter("format", "json")
			// ponytail: SearXNG 无标准 count 参数，用 pageno 分页；count 较大时取前 N 条
			.addQueryParameter("pageno", "1")
			.build();

		// 反爬伪装：从 UserAgentPool 随机选 UA + 补全浏览器伪装头（与 WebFetch/WebSearch 共享同一套）
		// ponytail: SearXNG 默认未启用 limiter，但部署方启用 botdetection 时裸 UA 会被拦
		String fullUrlStr = fullUrl.toString();
		Request request = UserAgentPool
			.applyBrowserHeaders(new Request.Builder().url(fullUrl), UserAgentPool.random(), fullUrlStr)
			.header("Accept", "application/json")
			.get()
			.build();

		try (Response response = currentHttpClient().newCall(request).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("SearXNG 返回 HTTP " + response.code() + ": " + response.message());
			}
			String body = response.body() != null ? response.body().string() : "{}";
			List<SearchResult> all = parseResponse(body);
			// 截断到 count 条
			return all.size() > count ? new ArrayList<>(all.subList(0, count)) : all;
		}
	}

	/**
	 * 健康检查：发起一次最小 {@code GET /search?format=json&q=ping} 仅校验 HTTP 200。
	 * <p>
	 * 覆盖默认 {@link WebSearchProvider#ping()} 的 {@code search("ping", 1)} 实现， 避免消耗搜索配额； 只验证
	 * SearXNG 实例可达 + JSON 输出已启用，不解析响应内容。
	 * </p>
	 * <p>
	 * ponytail: 复用 {@code currentHttpClient()}（基于 {@code search.timeoutMs}）。 探针在独立虚拟线程中跑，
	 * scheduleWithFixedDelay 保证下次探针等当前全部完成后才调度，超时 15s 可接受； OkHttp 4.x 的 OkHttpClient 未实现
	 * AutoCloseable，无法 try-with-resources 构造临时客户端， 复用现有客户端是最简方案。
	 * </p>
	 */
	@Override
	public void ping() throws Exception {
		ToolConfigPort.Web.Search.SearXng searxng = config.web().search().searxng();
		HttpUrl url = HttpUrl.parse(searxng.baseUrl());
		if (url == null) {
			throw new IllegalStateException("SearXNG base-url 配置无效: " + searxng.baseUrl());
		}
		HttpUrl fullUrl = url.newBuilder()
			.addPathSegment("search")
			.addQueryParameter("q", "ping")
			.addQueryParameter("format", "json")
			.addQueryParameter("pageno", "1")
			.build();
		String fullUrlStr = fullUrl.toString();
		Request request = UserAgentPool
			.applyBrowserHeaders(new Request.Builder().url(fullUrl), UserAgentPool.random(), fullUrlStr)
			.header("Accept", "application/json")
			.get()
			.build();
		try (Response response = currentHttpClient().newCall(request).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("SearXNG ping 返回 HTTP " + response.code() + ": " + response.message());
			}
		}
	}

	/**
	 * 解析 SearXNG 响应，提取 {@code results[]} 映射为 {@link SearchResult} 列表。
	 * <p>
	 * ponytail: 用 JsonNode 直接读取，避免为 SearXNG 响应定义完整 record 映射。 SearXNG 响应结构:
	 * {@code {"results":[{"title","url","content","engine"}]}}。
	 * </p>
	 * @param responseBody 响应体 JSON 字符串
	 * @return 搜索结果列表（响应异常时返回空列表）
	 */
	private List<SearchResult> parseResponse(String responseBody) throws IOException {
		JsonNode root = objectMapper.readTree(responseBody);
		JsonNode results = root.path("results");
		if (!results.isArray()) {
			log.warn("[SEARXNG] 响应无 results 数组，原始响应: {}",
					responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody);
			return List.of();
		}
		List<SearchResult> list = new ArrayList<>(results.size());
		for (JsonNode item : results) {
			String title = item.path("title").asString("");
			String url = item.path("url").asString("");
			String content = item.path("content").asString("");
			if (!url.isEmpty()) {
				list.add(new SearchResult(title, url, content, null));
			}
		}
		return list;
	}

}
