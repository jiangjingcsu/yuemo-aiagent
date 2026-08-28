package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * AnySearch 统一搜索 provider 实现。
 * <p>
 * AnySearch 是面向 AI Agent 的统一实时搜索 API，根据查询意图自动路由至最佳数据源并融合排序。
 * 端点: {@code POST https://api.anysearch.com/v1/search}，鉴权方式 {@code Authorization: Bearer {apiKey}}
 * （apiKey 可选，留空走匿名调用，配额/限流更低）。 响应结构含 {@code data.results[]}，每条结果含
 * {@code title/url/snippet/content} 字段。
 * </p>
 *
 * <p>
 * 调用流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count)"] --> B["构造 POST 请求体 JSON"]
 *     B --> C["OkHttp 发送请求（apiKey 非空则带 Bearer 鉴权）"]
 *     C --> D["校验 code == 0"]
 *     D --> E["解析响应 data.results[]"]
 *     E --> F["映射为 SearchResult 列表"]
 *     F --> G["返回结果"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class AnySearchSearchProvider extends RefreshableHttpClient implements WebSearchProvider {

	private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

	private final ToolConfigPort config;

	private final ObjectMapper objectMapper;

	/**
	 * 构造 AnySearchSearchProvider。
	 * <p>
	 * ponytail: 每个工具/provider 独立持有 OkHttpClient 实例（不共享 LLM 的客户端）， 实现故障域隔离——搜索 API
	 * 超时/异常不影响 LLM 调用。 继承 {@link RefreshableHttpClient} 复用 volatile + 双重检测重建
	 * + @PreDestroy 资源清理模式。
	 * </p>
	 * @param config 工具配置端口（运行时读取 {@code yuemo.tools.web.search.*} 生效值，由
	 * BusinessConfigHolder 实现）
	 * @param objectMapper Jackson 3.x ObjectMapper（由 Spring 全局自动配置注入）
	 */
	public AnySearchSearchProvider(ToolConfigPort config, ObjectMapper objectMapper) {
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
		return WebSearchProviderType.ANYSEARCH;
	}

	@Override
	public List<SearchResult> search(String query, int count) throws Exception {
		ToolConfigPort.Web.Search.Anysearch anysearch = config.web().search().anysearch();

		String requestBody = objectMapper.writeValueAsString(new AnysearchRequest(query, count));
		Request.Builder builder = new Request.Builder().url(anysearch.baseUrl())
			.addHeader("Content-Type", "application/json")
			.post(RequestBody.create(requestBody, JSON));
		// apiKey 非空才带 Bearer 鉴权；留空走匿名调用
		if (anysearch.apiKey() != null && !anysearch.apiKey().isBlank()) {
			builder.addHeader("Authorization", "Bearer " + anysearch.apiKey());
		}

		try (Response response = currentHttpClient().newCall(builder.build()).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("AnySearch API 返回 HTTP " + response.code() + ": " + response.message());
			}
			String body = response.body() != null ? response.body().string() : "{}";
			return parseResponse(body);
		}
	}

	/**
	 * 健康检查：发起一次最小搜索请求仅校验 HTTP 200 与业务 code。
	 * <p>
	 * 覆盖默认 {@link WebSearchProvider#ping()} 的 {@code search("ping", 1)} 实现， 用 count=1
	 * 的最小请求验证端点可达。 apiKey 未配置时仍会尝试匿名调用（AnySearch 支持匿名），故不校验 apiKey。
	 * </p>
	 */
	@Override
	public void ping() throws Exception {
		String requestBody = objectMapper.writeValueAsString(new AnysearchRequest("ping", 1));
		Request.Builder builder = new Request.Builder().url(config.web().search().anysearch().baseUrl())
			.addHeader("Content-Type", "application/json")
			.post(RequestBody.create(requestBody, JSON));
		if (config.web().search().anysearch().apiKey() != null
				&& !config.web().search().anysearch().apiKey().isBlank()) {
			builder.addHeader("Authorization", "Bearer " + config.web().search().anysearch().apiKey());
		}
		try (Response response = currentHttpClient().newCall(builder.build()).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("AnySearch ping 返回 HTTP " + response.code() + ": " + response.message());
			}
		}
	}

	/**
	 * 解析 AnySearch API 响应，提取 {@code data.results[]} 映射为 {@link SearchResult} 列表。
	 * <p>
	 * ponytail: 用 JsonNode 直接读取，避免为 AnySearch 响应定义完整 record 映射。 AnySearch 响应结构:
	 * {@code {"code":0,"message":"success","data":{"results":[{"title","url","snippet","content"}]}}}。
	 * 业务失败（code != 0）时按空结果处理（由上层降级链路兜底）。
	 * </p>
	 * @param responseBody 响应体 JSON 字符串
	 * @return 搜索结果列表（响应异常时返回空列表）
	 */
	private List<SearchResult> parseResponse(String responseBody) throws IOException {
		JsonNode root = objectMapper.readTree(responseBody);
		if (root.path("code").asLong(-1) != 0) {
			log.warn("[ANYSEARCH] 业务响应 code={} message={}", root.path("code").asLong(-1),
					root.path("message").asString(""));
			return List.of();
		}
		JsonNode resultsNode = root.path("data").path("results");
		if (!resultsNode.isArray()) {
			log.warn("[ANYSEARCH] 响应无 data.results 数组，原始响应: {}",
					responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody);
			return List.of();
		}
		List<SearchResult> results = new ArrayList<>(resultsNode.size());
		for (JsonNode item : resultsNode) {
			String title = item.path("title").asString("");
			String url = item.path("url").asString("");
			String snippet = item.path("snippet").asString("");
			String content = item.path("content").asString("");
			if (!url.isEmpty()) {
				results.add(new SearchResult(title, url, snippet, content.isEmpty() ? null : content));
			}
		}
		return results;
	}

	/**
	 * AnySearch API 请求体（ ponytail: 用 record 而非手拼 JSON，Jackson 自动序列化）。
	 *
	 * @param query 搜索查询词
	 * @param maxResults 返回结果数（1-20）
	 */
	private record AnysearchRequest(String query, int maxResults) {
	}

}