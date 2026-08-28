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
 * 博查（Bocha）搜索 provider 实现。
 * <p>
 * 博查是国内可用的 LLM 友好搜索 API，注册送免费额度，被腾讯元器/字节扣子/钉钉 AI 助理采用。 端点:
 * {@code POST https://api.bochaai.com/v1/web-search}，鉴权方式 {@code Authorization: Bearer {apiKey}}。 响应结构
 * 含 {@code webPages.value[]}，每条结果含 {@code name/url/snippet/summary} 字段。
 * </p>
 *
 * <p>
 * 调用流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count)"] --> B["校验 apiKey 非空"]
 *     B --> C["构造 POST 请求体 JSON"]
 *     C --> D["OkHttp 发送请求 + Bearer 鉴权"]
 *     D --> E["解析响应 webPages.value[]"]
 *     E --> F["映射为 SearchResult 列表"]
 *     F --> G["返回结果"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class BochaSearchProvider extends RefreshableHttpClient implements WebSearchProvider {

	private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

	private final ToolConfigPort config;

	private final ObjectMapper objectMapper;

	/**
	 * 构造 BochaSearchProvider。
	 * <p>
	 * ponytail: 每个工具/provider 独立持有 OkHttpClient 实例（不共享 LLM 的客户端）， 实现故障域隔离——搜索 API
	 * 超时/异常不影响 LLM 调用。 OkHttp 实例本身线程安全，单例复用即可。 继承 {@link RefreshableHttpClient} 复用
	 * volatile + 双重检测重建 + @PreDestroy 资源清理模式。
	 * </p>
	 * @param config 工具配置端口（运行时读取 {@code yuemo.tools.web.search.*} 生效值，由
	 * BusinessConfigHolder 实现）
	 * @param objectMapper Jackson 3.x ObjectMapper（由 Spring 全局自动配置注入）
	 */
	public BochaSearchProvider(ToolConfigPort config, ObjectMapper objectMapper) {
		this.config = config;
		this.objectMapper = objectMapper;
	}

	/**
	 * 获取当前生效的 OkHttpClient（timeoutMs 变化时由基类双重检测重建）。
	 * <p>
	 * 委托 {@link RefreshableHttpClient#currentHttpClient(int, int)}，每次从
	 * {@link ToolConfigPort} 实时读取 {@code search.timeoutMs} 与 {@code connectTimeoutCapMs}，
	 * 与 {@code WebFetchToolExecutor} 同模式。
	 * </p>
	 */
	private OkHttpClient currentHttpClient() {
		return currentHttpClient(config.web().search().timeoutMs(), config.web().search().connectTimeoutCapMs());
	}

	@Override
	public WebSearchProviderType name() {
		return WebSearchProviderType.BOCHA;
	}

	@Override
	public List<SearchResult> search(String query, int count) throws Exception {
		ToolConfigPort.Web.Search.Bocha bocha = config.web().search().bocha();
		if (bocha.apiKey() == null || bocha.apiKey().isBlank()) {
			throw new IllegalStateException("博查 API key 未配置，请在 application.yml 设置 yuemo.tools.web.search.bocha.api-key "
					+ "或通过环境变量 BOCHA_API_KEY 注入。注册地址: https://open.bochaai.com/");
		}

		String requestBody = objectMapper.writeValueAsString(new BochaRequest(query, count, true));
		Request request = new Request.Builder().url(bocha.baseUrl())
			.addHeader("Authorization", "Bearer " + bocha.apiKey())
			.addHeader("Content-Type", "application/json")
			.post(RequestBody.create(requestBody, JSON))
			.build();

		try (Response response = currentHttpClient().newCall(request).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("博查 API 返回 HTTP " + response.code() + ": " + response.message());
			}
			String body = response.body() != null ? response.body().string() : "{}";
			return parseResponse(body);
		}
	}

	/**
	 * 健康检查：先校验 apiKey 已配置，再发起一次最小搜索请求仅校验 HTTP 200。
	 * <p>
	 * 覆盖默认 {@link WebSearchProvider#ping()} 的 {@code search("ping", 1)} 实现， 用 count=1
	 * 的最小请求验证 apiKey 有效性 + 端点可达，不解析响应内容。 apiKey 未配置时直接视为不可用（不抛栈），让降级链路跳过博查。
	 * </p>
	 * <p>
	 * ponytail: 复用 {@code currentHttpClient()}（基于 {@code search.timeoutMs}）。 探针在独立虚拟线程中跑，
	 * scheduleWithFixedDelay 保证下次探针等当前全部完成后才调度，超时 15s 可接受； OkHttp 4.x 的 OkHttpClient 未实现
	 * AutoCloseable，无法 try-with-resources 构造临时客户端， 复用现有客户端是最简方案。
	 * </p>
	 */
	@Override
	public void ping() throws Exception {
		ToolConfigPort.Web.Search.Bocha bocha = config.web().search().bocha();
		if (bocha.apiKey() == null || bocha.apiKey().isBlank()) {
			throw new IllegalStateException("博查 API key 未配置");
		}
		String requestBody = objectMapper.writeValueAsString(new BochaRequest("ping", 1, false));
		Request request = new Request.Builder().url(bocha.baseUrl())
			.addHeader("Authorization", "Bearer " + bocha.apiKey())
			.addHeader("Content-Type", "application/json")
			.post(RequestBody.create(requestBody, JSON))
			.build();
		try (Response response = currentHttpClient().newCall(request).execute()) {
			if (!response.isSuccessful()) {
				throw new IOException("博查 ping 返回 HTTP " + response.code() + ": " + response.message());
			}
		}
	}

	/**
	 * 解析博查 API 响应，提取 {@code webPages.value[]} 映射为 {@link SearchResult} 列表。
	 * <p>
	 * ponytail: 用 JsonNode 直接读取，避免为博查响应定义完整 record 映射。 博查响应结构:
	 * {@code {"webPages":{"value":[{"name","url","snippet","summary","datePublished"}]}}}。
	 * </p>
	 * @param responseBody 响应体 JSON 字符串
	 * @return 搜索结果列表（响应异常时返回空列表）
	 */
	private List<SearchResult> parseResponse(String responseBody) throws IOException {
		JsonNode root = objectMapper.readTree(responseBody);
		JsonNode value = root.path("webPages").path("value");
		if (!value.isArray()) {
			log.warn("[BOCHA] 响应无 webPages.value 数组，原始响应: {}",
					responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody);
			return List.of();
		}
		List<SearchResult> results = new ArrayList<>(value.size());
		for (JsonNode item : value) {
			String title = item.path("name").asString("");
			String url = item.path("url").asString("");
			String snippet = item.path("snippet").asString("");
			String summary = item.path("summary").asString("");
			if (!url.isEmpty()) {
				results.add(new SearchResult(title, url, snippet, summary.isEmpty() ? null : summary));
			}
		}
		return results;
	}

	/**
	 * 博查 API 请求体（ ponytail: 用 record 而非手拼 JSON，Jackson 自动序列化）。
	 *
	 * @param query 搜索查询词
	 * @param count 返回结果数
	 * @param summary 是否返回 summary 摘要字段（LLM 友好，设为 true）
	 */
	private record BochaRequest(String query, int count, boolean summary) {
	}

}
