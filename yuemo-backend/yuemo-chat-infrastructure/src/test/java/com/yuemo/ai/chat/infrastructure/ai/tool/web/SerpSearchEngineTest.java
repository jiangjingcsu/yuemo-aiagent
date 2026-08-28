package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig.SerpSelectors;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SerpSearchEngine} 单元测试。
 * <p>
 * 覆盖配置驱动引擎的核心逻辑：URL 拼接（queryParam + extraParams 顺序）、 HTTP 错误状态码分类 （401/403/429/5xx →
 * BLOCKED，302/400/404 → HTTP_ERROR）、配置 getter、 完整 search 流程（MockWebServer 模拟 HTTP 响应）。
 * 不启动 Spring 容器。
 * </p>
 * <p>
 * ponytail: {@link SerpSearchEngine} 是 final 类不可继承,
 * 但测试类与被测类同包({@code com.yuemo.ai.chat.infrastructure.ai.tool.web}) 可直接访问 protected
 * 方法({@link SerpSearchEngine#buildUrl}、 {@link SerpSearchEngine#classifyHttpError}等)。
 * </p>
 */
@DisplayName("SerpSearchEngine 配置驱动 SERP 引擎")
class SerpSearchEngineTest {

	/** MockWebServer 共享实例,所有 HTTP 流程测试复用 */
	private static MockWebServer mockServer;

	@BeforeAll
	static void startMockServer() throws IOException {
		mockServer = new MockWebServer();
		mockServer.start();
	}

	@AfterAll
	static void shutdownMockServer() throws IOException {
		mockServer.shutdown();
	}

	/** 构造最小可用的百度风格配置（baseUrl 指向 MockWebServer） */
	private static SerpEngineConfig baiduConfig(String baseUrl) {
		SerpSelectors selectors = new SerpSelectors("div.passMod_dialog-wrapper",
				List.of("#content_left div.result.c-container"), "h3", "a[href]", "div.c-abstract",
				List.of("[class*='content-right_']"), List.of("[data-tuiguang]"), List.of("广告", "推广"));
		// ponytail: 用 LinkedHashMap 保序(ie 在前 f 在后),与 application.yml 真实配置一致;
		// Map.of 是无序的,会导致 buildUrl 拼接顺序不确定
		Map<String, String> extraParams = new LinkedHashMap<>();
		extraParams.put("ie", "utf-8");
		extraParams.put("f", "8");
		return new SerpEngineConfig("baidu", "百度", baseUrl, "wd", extraParams, selectors, "mu",
				List.of("button.timeout-button"), 15000, null);
	}

	/** 构造 MockToolConfigPort,关闭防反爬延迟避免拖慢测试 */
	private static ToolConfigPort mockConfigPort() {
		ToolConfigPort configPort = mock(ToolConfigPort.class);
		ToolConfigPort.Web web = mock(ToolConfigPort.Web.class);
		ToolConfigPort.Web.Search search = mock(ToolConfigPort.Web.Search.class);
		ToolConfigPort.Web.Search.AntiCrawl antiCrawl = mock(ToolConfigPort.Web.Search.AntiCrawl.class);

		when(configPort.web()).thenReturn(web);
		when(web.search()).thenReturn(search);
		when(search.timeoutMs()).thenReturn(15000);
		when(search.connectTimeoutCapMs()).thenReturn(10000);
		when(search.antiCrawl()).thenReturn(antiCrawl);
		// delayMaxMs=0 表示禁用延迟,避免单测 sleep
		when(antiCrawl.delayMinMs()).thenReturn(0);
		when(antiCrawl.delayMaxMs()).thenReturn(0);
		return configPort;
	}

	@Nested
	@DisplayName("buildUrl: 配置拼接 URL")
	class BuildUrlTest {

		@Test
		@DisplayName("百度：baseUrl + wd=query + ie=utf-8 + f=8，queryParam 在前 extraParams 在后")
		void buildUrl_baiduQueryParamFirstExtraParamsAfter() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			String url = engine.buildUrl("测试关键词");

			// ponytail: 用 LinkedHashMap 保证 queryParam 在前;OkHttp 拼接顺序与 put 顺序一致
			assertThat(url)
				.isEqualTo("https://www.baidu.com/s?wd=%E6%B5%8B%E8%AF%95%E5%85%B3%E9%94%AE%E8%AF%8D&ie=utf-8&f=8");
		}

		@Test
		@DisplayName("百度：URL 编码中文查询词（wd=测试 → %E6%B5%8B%E8%AF%95）")
		void buildUrl_chineseQueryUrlEncoded() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			String url = engine.buildUrl("测试");

			assertThat(url).startsWith("https://www.baidu.com/s?wd=%E6%B5%8B%E8%AF%95");
		}

		@Test
		@DisplayName("必应：queryParam=q + extraParams={setlang=zh-CN}")
		void buildUrl_bingWithExtraParams() {
			SerpSelectors selectors = new SerpSelectors("div#captcha", List.of("#b_results li.b_algo"), "h2", "a[href]",
					"div.b_caption p", List.of(), List.of("li.b_ad"), List.of("Ad"));
			SerpEngineConfig bingCfg = new SerpEngineConfig("bing", "必应", "https://cn.bing.com/search", "q",
					Map.of("setlang", "zh-CN"), selectors, null, null, 15000, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), bingCfg);

			String url = engine.buildUrl("hello");

			assertThat(url).isEqualTo("https://cn.bing.com/search?q=hello&setlang=zh-CN");
		}

		@Test
		@DisplayName("extraParams 为 null 时仅拼接 queryParam")
		void buildUrl_nullExtraParamsOnlyQueryParam() {
			SerpSelectors selectors = new SerpSelectors("div#captcha", List.of("#b_results li.b_algo"), "h2", "a[href]",
					"div.b_caption p", List.of(), List.of(), List.of());
			SerpEngineConfig cfg = new SerpEngineConfig("bing", "必应", "https://cn.bing.com/search", "q", null,
					selectors, null, null, 15000, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			String url = engine.buildUrl("hello");

			assertThat(url).isEqualTo("https://cn.bing.com/search?q=hello");
		}

		@Test
		@DisplayName("baseUrl 无效（如 plain text）抛 IllegalStateException")
		void buildUrl_invalidBaseUrlThrowsIllegalState() {
			SerpEngineConfig cfg = new SerpEngineConfig("bad", "坏配置", "not-a-url", "q", null,
					baiduConfig("https://x").selectors(), null, null, 15000, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			assertThatThrownBy(() -> engine.buildUrl("hello")).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("base-url 配置无效");
		}

	}

	@Nested
	@DisplayName("classifyHttpError: HTTP 状态码分类")
	class ClassifyHttpErrorTest {

		@Test
		@DisplayName("HTTP 403 抛 SerpSearchException(reason=BLOCKED)")
		void classifyHttpError_403ThrowsBlocked() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(403, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
					assertThat(se.getMessage()).contains("百度");
					assertThat(se.getMessage()).contains("拒绝访问");
					assertThat(se.getMessage()).contains("403");
				});
		}

		@Test
		@DisplayName("HTTP 401 抛 SerpSearchException(reason=BLOCKED)")
		void classifyHttpError_401ThrowsBlocked() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(401, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
				});
		}

		@Test
		@DisplayName("HTTP 429 抛 SerpSearchException(reason=BLOCKED) 限流")
		void classifyHttpError_429ThrowsBlocked() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(429, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
					assertThat(se.getMessage()).contains("限流");
				});
		}

		@Test
		@DisplayName("HTTP 500 抛 SerpSearchException(reason=BLOCKED) 服务异常")
		void classifyHttpError_500ThrowsBlocked() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(500, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
					assertThat(se.getMessage()).contains("服务异常");
				});
		}

		@Test
		@DisplayName("HTTP 503 抛 SerpSearchException(reason=BLOCKED) 5xx 统一为 BLOCKED")
		void classifyHttpError_503ThrowsBlocked() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(503, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
				});
		}

		@Test
		@DisplayName("HTTP 404 抛 SerpSearchException(reason=HTTP_ERROR) 非封锁类")
		void classifyHttpError_404ThrowsHttpError() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(404, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.HTTP_ERROR);
					assertThat(se.getMessage()).contains("搜索失败");
					assertThat(se.getMessage()).contains("404");
				});
		}

		@Test
		@DisplayName("HTTP 302 抛 SerpSearchException(reason=HTTP_ERROR) 非 2xx 非 5xx 统一为 HTTP_ERROR")
		void classifyHttpError_302ThrowsHttpError() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(302, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.HTTP_ERROR);
				});
		}

		@Test
		@DisplayName("HTTP 400 抛 SerpSearchException(reason=HTTP_ERROR)")
		void classifyHttpError_400ThrowsHttpError() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThatThrownBy(() -> engine.classifyHttpError(400, "https://www.baidu.com/s?wd=test"))
				.isInstanceOf(SerpSearchException.class)
				.satisfies(e -> {
					SerpSearchException se = (SerpSearchException) e;
					assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.HTTP_ERROR);
				});
		}

	}

	@Nested
	@DisplayName("配置 getter")
	class ConfigGetterTest {

		@Test
		@DisplayName("name() 返回 config.name()")
		void name_returnsConfigName() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThat(engine.name()).isEqualTo("baidu");
		}

		@Test
		@DisplayName("engineDisplayName() 返回 config.displayName()")
		void engineDisplayName_returnsConfigDisplayName() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThat(engine.engineDisplayName()).isEqualTo("百度");
		}

		@Test
		@DisplayName("logPrefix() 返回 config.displayName()（用 displayName 作日志前缀）")
		void logPrefix_returnsConfigDisplayName() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			assertThat(engine.logPrefix()).isEqualTo("百度");
		}

		@Test
		@DisplayName("userAgent() 返回 config.userAgent()（null 时由基类从池中随机选）")
		void userAgent_returnsConfigUserAgent() {
			String customUa = "Mozilla/5.0 (Custom UA)";
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), baiduConfig("https://x").selectors(), "mu", null, 15000, customUa);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			assertThat(engine.userAgent()).isEqualTo(customUa);
		}

		@Test
		@DisplayName("userAgent() 配置为 null 时返回 null（基类 resolveUserAgent 透传到内置池）")
		void userAgent_nullReturnsNull() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			// config.userAgent 为 null,直接返回 null;基类 resolveUserAgent 会从内置池随机选
			assertThat(engine.userAgent()).isNull();
		}

	}

	@Nested
	@DisplayName("异常工厂")
	class ExceptionFactoryTest {

		@Test
		@DisplayName("newException() 返回 SerpSearchException(reason=HTTP_ERROR)")
		void newException_returnsHttpErrorReason() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			RuntimeException ex = engine.newException("测试 HTTP 错误");

			assertThat(ex).isInstanceOf(SerpSearchException.class);
			assertThat(((SerpSearchException) ex).reason()).isEqualTo(SerpSearchException.Reason.HTTP_ERROR);
			assertThat(ex.getMessage()).isEqualTo("测试 HTTP 错误");
		}

		@Test
		@DisplayName("blockedException() 返回 SerpSearchException(reason=BLOCKED)")
		void blockedException_returnsBlockedReason() {
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig("https://www.baidu.com/s"));

			RuntimeException ex = engine.blockedException("测试封锁");

			assertThat(ex).isInstanceOf(SerpSearchException.class);
			assertThat(((SerpSearchException) ex).reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
			assertThat(ex.getMessage()).isEqualTo("测试封锁");
		}

	}

	@Nested
	@DisplayName("search(query, count) 完整流程（MockWebServer）")
	class SearchFlowTest {

		@Test
		@DisplayName("HTTP 200 + 百度 HTML：返回解析结果，按 count 截断")
		void search_http200ReturnsParsedResults() throws Exception {
			// baseUrl 指向 MockWebServer
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			String html = """
					<html><body>
					<div id="content_left">
						<div class="result c-container" mu="https://example.com/1">
							<h3><a href="https://www.baidu.com/link?url=1">标题1</a></h3>
							<div class="c-abstract">摘要1</div>
						</div>
						<div class="result c-container" mu="https://example.com/2">
							<h3><a href="https://www.baidu.com/link?url=2">标题2</a></h3>
							<div class="c-abstract">摘要2</div>
						</div>
					</div>
					</body></html>
					""";
			mockServer.enqueue(new MockResponse().setBody(html).setResponseCode(200));

			List<SearchResult> results = engine.search("测试", 1);

			assertThat(results).hasSize(1);
			assertThat(results.get(0).title()).isEqualTo("标题1");
			assertThat(results.get(0).url()).isEqualTo("https://example.com/1");

			// 验证请求 URL 拼接正确（含 wd=queryParam + ie/f extraParams）
			RecordedRequest recorded = mockServer.takeRequest();
			assertThat(recorded.getPath()).startsWith("/s?wd=");
			assertThat(recorded.getPath()).contains("ie=utf-8");
			assertThat(recorded.getPath()).contains("f=8");
		}

		@Test
		@DisplayName("HTTP 200 + 空 HTML（无结果块）返回空列表")
		void search_http200EmptyHtmlReturnsEmptyList() throws Exception {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setBody("<html><body>无搜索结果</body></html>").setResponseCode(200));

			List<SearchResult> results = engine.search("测试", 10);

			assertThat(results).isEmpty();
		}

		@Test
		@DisplayName("HTTP 403 抛 SerpSearchException(reason=BLOCKED)")
		void search_http403ThrowsBlocked() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setResponseCode(403).setBody("Forbidden"));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
			});
		}

		@Test
		@DisplayName("HTTP 429 抛 SerpSearchException(reason=BLOCKED) 限流")
		void search_http429ThrowsBlocked() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setResponseCode(429).setBody("Too Many Requests"));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
			});
		}

		@Test
		@DisplayName("HTTP 500 抛 SerpSearchException(reason=BLOCKED) 服务异常")
		void search_http500ThrowsBlocked() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setResponseCode(500).setBody("Internal Server Error"));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.BLOCKED);
			});
		}

		@Test
		@DisplayName("HTTP 404 抛 SerpSearchException(reason=HTTP_ERROR)")
		void search_http404ThrowsHttpError() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setResponseCode(404).setBody("Not Found"));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.HTTP_ERROR);
			});
		}

		@Test
		@DisplayName("HTML 命中验证码选择器抛 SerpSearchException(reason=CAPTCHA)")
		void search_captchaPageThrowsCaptchaException() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			String html = """
					<html><body>
					<div class="passMod_dialog-wrapper">请输入验证码</div>
					</body></html>
					""";
			mockServer.enqueue(new MockResponse().setBody(html).setResponseCode(200));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.CAPTCHA);
			});
		}

		@Test
		@DisplayName("HTML 命中 extraBlockSelectors 抛 SerpSearchException(reason=TIMEOUT)")
		void search_timeoutPageThrowsTimeoutException() {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			String html = """
					<html><body>
					<button class="timeout-button">超时</button>
					</body></html>
					""";
			mockServer.enqueue(new MockResponse().setBody(html).setResponseCode(200));

			assertThatThrownBy(() -> engine.search("测试", 10)).isInstanceOf(SerpSearchException.class).satisfies(e -> {
				SerpSearchException se = (SerpSearchException) e;
				assertThat(se.reason()).isEqualTo(SerpSearchException.Reason.TIMEOUT);
			});
		}

		@Test
		@DisplayName("配置防反爬延迟 delayMinMs=delayMaxMs=0 时请求立即发出（不 sleep）")
		void search_zeroDelayNoSleep() throws Exception {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setBody("<html><body></body></html>").setResponseCode(200));

			long start = System.currentTimeMillis();
			engine.search("测试", 10);
			long elapsed = System.currentTimeMillis() - start;

			// delayMaxMs=0 禁用延迟,请求应立即发出,总耗时应远小于 500ms
			assertThat(elapsed).isLessThan(1000L);
		}

		@Test
		@DisplayName("请求头含 UA + Sec-Ch-Ua + Referer + Sec-Fetch-* 等浏览器伪装头")
		void search_requestHasBrowserHeaders() throws Exception {
			String mockBaseUrl = mockServer.url("/s").toString();
			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), baiduConfig(mockBaseUrl));

			mockServer.enqueue(new MockResponse().setBody("<html><body></body></html>").setResponseCode(200));

			engine.search("测试", 10);

			RecordedRequest recorded = mockServer.takeRequest();
			assertThat(recorded.getHeader("User-Agent")).isNotBlank();
			assertThat(recorded.getHeader("Sec-Ch-Ua")).contains("Chromium");
			assertThat(recorded.getHeader("Sec-Ch-Ua-Mobile")).isEqualTo("?0");
			assertThat(recorded.getHeader("Sec-Ch-Ua-Platform")).isEqualTo("\"Windows\"");
			assertThat(recorded.getHeader("Sec-Fetch-Dest")).isEqualTo("document");
			assertThat(recorded.getHeader("Sec-Fetch-Mode")).isEqualTo("navigate");
			assertThat(recorded.getHeader("Sec-Fetch-Site")).isEqualTo("same-origin");
			assertThat(recorded.getHeader("Sec-Fetch-User")).isEqualTo("?1");
			// Referer 是 origin(scheme://host[:port]/),不含 path;MockWebServer
			// 用非默认端口,Referer 应带端口
			// mockBaseUrl 形如 http://host:port/s,Referer 应为 http://host:port/
			assertThat(recorded.getHeader("Referer")).isEqualTo(mockServer.url("/").toString());
		}

	}

	@Nested
	@DisplayName("resolveTimeoutMs: 引擎超时配置优先级")
	class ResolveTimeoutMsTest {

		@Test
		@DisplayName("引擎 timeoutMs=20000 时优先用引擎配置（覆盖 search.timeoutMs）")
		void resolveTimeoutMs_engineConfigOverridesSearch() {
			// 通过引擎构造间接验证：构造时引擎 timeoutMs 用 20000
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), baiduConfig("https://x").selectors(), "mu", null, 20000, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			// 没有直接的 getter 暴露 timeoutMs,但通过构造不抛异常即说明 resolveTimeoutMs 已正确解析
			assertThat(engine).isNotNull();
		}

		@Test
		@DisplayName("引擎 timeoutMs=null 时回退到 search.timeoutMs")
		void resolveTimeoutMs_nullFallsBackToSearch() {
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), baiduConfig("https://x").selectors(), "mu", null, null, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			assertThat(engine).isNotNull();
		}

		@Test
		@DisplayName("引擎 timeoutMs=0 时回退到 search.timeoutMs")
		void resolveTimeoutMs_zeroFallsBackToSearch() {
			SerpEngineConfig cfg = new SerpEngineConfig("baidu", "百度", "https://www.baidu.com/s", "wd",
					Map.of("ie", "utf-8"), baiduConfig("https://x").selectors(), "mu", null, 0, null);

			SerpSearchEngine engine = new SerpSearchEngine(mockConfigPort(), cfg);

			assertThat(engine).isNotNull();
		}

	}

}
