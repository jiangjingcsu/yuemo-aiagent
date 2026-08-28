package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * SERP 搜索引擎基类(聚合子引擎通用模板,实现 {@link SearchEngine})。
 * <p>
 * 封装各引擎相同的 HTTP 抓取流程:构建 URL → 三层防反爬(随机延迟 + UA 池轮换 + 请求头补全) → GET →
 * 错误状态码分类 → Parser 解析 → count 截断。 子类只需实现 {@link #buildUrl(String)}、{@link #parse(String)}、
 * {@link #classifyHttpError(int, String)} 和配置 getter({@link #userAgent()}、{@link #logPrefix()})。
 * </p>
 *
 * <p>
 * <b>三层防反爬机制</b>(基类统一执行,子类无感知):
 * <ul>
 * <li>请求间随机延迟:每次请求前 sleep [delayMinMs, delayMaxMs] 区间的随机时间,避免高频请求触发频控(429)和 IP 封禁。
 * {@code delayMaxMs=0} 表示禁用延迟。</li>
 * <li>内置 UA 池轮换:子类 {@link #userAgent()} 返回 blank 时,从 {@link UserAgentPool} 内置池(5 个 Chrome/Edge
 * on Windows 不同版本)随机选一个 UA,防止单一 UA 被指纹识别。子类返回非 blank 则固定使用(向后兼容)。</li>
 * <li>请求头补全:委托 {@link UserAgentPool#applyBrowserHeaders} 补全 Referer(基于 baseUrl origin) +
 * Sec-Fetch-* (伪装浏览器导航请求) + Sec-Ch-Ua/Sec-Ch-Ua-Platform (Client Hints,根据选中的 UA 动态生成版本号和平台) +
 * Upgrade-Insecure-Requests。补全后请求头与真实 Chrome 浏览器导航请求一致。</li>
 * </ul>
 * </p>
 *
 * <p>
 * 工具执行流程:
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count)"] --> B["applyAntiCrawlDelay 请求前随机延迟"]
 *     B --> C["buildUrl(query) 子类实现 URL 编码"]
 *     C --> D["resolveUserAgent: 子类配置非空用配置,空则从内置池随机选"]
 *     D --> E["buildRequest: 委托 UserAgentPool.applyBrowserHeaders 补全伪装头"]
 *     E --> F["OkHttp GET"]
 *     F --> G{"HTTP 200?"}
 *     G -- 否 --> H["classifyHttpError 子类抛语义化异常"]
 *     G -- 是 --> I["parse(body) 子类调用 Parser"]
 *     I --> J{"检测到验证码?"}
 *     J -- 是 --> K["抛验证码异常"]
 *     J -- 否 --> L["按 count 截断结果列表"]
 *     L --> M["返回 List<SearchResult>"]
 * ```
 * @formatter:on
 */
@Slf4j
public abstract class AbstractSearchEngine implements SearchEngine {

	/** 默认 Accept-Language(中文优先) */
	private static final String DEFAULT_ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8";

	private final OkHttpClient httpClient;

	/** 请求前随机延迟下限(毫秒);0 表示不延迟 */
	private final int delayMinMs;

	/** 请求前随机延迟上限(毫秒);0 表示禁用延迟 */
	private final int delayMaxMs;

	/**
	 * 工具配置端口（子类注入后透传，用于运行时读取 {@code yuemo.tools.web.search.*} 生效值，支持 PATCH 热更新）。
	 * <p>
	 * 当前用于读取 {@link ToolConfigPort.Web.Search#connectTimeoutCapMs()}（连接阶段超时上限）。
	 * </p>
	 */
	private final ToolConfigPort configPort;

	/**
	 * 构造引擎。
	 * <p>
	 * ponytail: 独立持有 OkHttpClient 实例(与其他引擎/LLM 的客户端隔离), 实现故障域隔离——单引擎超时/异常不影响其他引擎。
	 * </p>
	 * <p>
	 * {@code configPort} 用于运行时读取 {@code connectTimeoutCapMs}，传入
	 * {@link OkHttpClients#create(int, int)} 控制连接阶段超时上限。 null 安全由
	 * {@link #resolveConnectTimeoutCapMs()} 兜底回退到
	 * {@link OkHttpClients#CONNECT_TIMEOUT_CAP_MS}。
	 * </p>
	 * @param configPort 工具配置端口（由子类注入并透传，运行时读取 {@code yuemo.tools.web.search.*} 生效值）
	 * @param timeoutMs HTTP 调用超时(毫秒)
	 * @param delayMinMs 请求前随机延迟下限(毫秒);0 表示不延迟
	 * @param delayMaxMs 请求前随机延迟上限(毫秒);0 表示禁用延迟
	 */
	protected AbstractSearchEngine(ToolConfigPort configPort, int timeoutMs, int delayMinMs, int delayMaxMs) {
		this.configPort = configPort;
		this.httpClient = OkHttpClients.create(timeoutMs, resolveConnectTimeoutCapMs());
		this.delayMinMs = delayMinMs;
		this.delayMaxMs = delayMaxMs;
	}

	/**
	 * 解析当前生效的连接阶段超时上限（毫秒）。
	 * <p>
	 * 优先从 {@link #configPort} 的 {@link ToolConfigPort.Web.Search#connectTimeoutCapMs()}
	 * 读取； 子段为 null 或字段为 0/负值时回退到 {@link OkHttpClients#CONNECT_TIMEOUT_CAP_MS}（10000ms）。
	 * </p>
	 * <p>
	 * 注意：本方法在构造函数中调用一次，{@code connectTimeoutCapMs} 变更后需重建 client 才能生效（与 timeoutMs 同模式）。
	 * ponytail: 当前未实现 connectTimeoutCapMs 变更热更新（仅 timeoutMs 变更重建），因 connectTimeoutCapMs
	 * 为系统级安全上限，变更频率极低，重建 client 开销可忽略。
	 * </p>
	 * @return 当前生效的连接阶段超时上限（毫秒）
	 */
	private int resolveConnectTimeoutCapMs() {
		return configPort.web().search().connectTimeoutCapMs();
	}

	@Override
	public final List<SearchResult> search(String query, int count) throws Exception {
		applyAntiCrawlDelay();
		String url = buildUrl(query);
		String ua = resolveUserAgent();
		Request request = buildRequest(url, ua);

		try (Response response = httpClient.newCall(request).execute()) {
			if (!response.isSuccessful()) {
				classifyHttpError(response.code(), url);
			}
			// ponytail: OkHttp BridgeInterceptor 在应用未显式设置 Accept-Encoding 时,会自动加 gzip
			// 并透明解压 response.body();手动设 Accept-Encoding: gzip 会绕过此机制导致拿到压缩字节。
			String body = response.body() != null ? response.body().string() : "";
			List<SearchResult> results = parse(body);
			if (results.size() > count) {
				results = results.subList(0, count);
			}
			if (results.isEmpty()) {
				log.warn("[{}] 搜索「{}」未返回任何结果(URL: {})", logPrefix(), query, url);
			}
			return results;
		}
	}

	/**
	 * 请求前随机延迟,避免高频请求触发频控。
	 * <p>
	 * {@code delayMaxMs=0} 表示禁用延迟(不 sleep)。延迟区间为 [delayMinMs, delayMaxMs]。
	 * </p>
	 */
	private void applyAntiCrawlDelay() throws InterruptedException {
		if (delayMaxMs <= 0) {
			return;
		}
		int min = Math.max(0, delayMinMs);
		int delay = delayMinMs == delayMaxMs ? min : ThreadLocalRandom.current().nextInt(min, delayMaxMs + 1);
		if (delay > 0) {
			Thread.sleep(delay);
		}
	}

	/**
	 * 解析本次请求使用的 User-Agent。
	 * <p>
	 * 子类 {@link #userAgent()} 返回非 blank 时固定使用(向后兼容用户自定义 UA); 返回 blank 时委托
	 * {@link UserAgentPool#random()} 从内置池随机选一个, 启用 UA 轮换防指纹识别。
	 * </p>
	 */
	private String resolveUserAgent() {
		String configured = userAgent();
		if (configured != null && !configured.isBlank()) {
			return configured;
		}
		return UserAgentPool.random();
	}

	/**
	 * 构建带完整防反爬请求头的 Request。
	 * <p>
	 * 委托 {@link UserAgentPool#applyBrowserHeaders} 一次性补全 UA + Client Hints + Sec-Fetch-*
	 * + Referer + Accept + 缓存控制头。 子类覆写 {@link #acceptLanguage()} 返回非默认值时,用
	 * {@code header()} 覆盖默认中文 Accept-Language(避免 OkHttp addHeader 同名字段重复)。
	 * </p>
	 * @param url 搜索引擎请求 URL
	 * @param ua 已解析的 User-Agent(可能是子类配置或池中随机选的)
	 */
	private Request buildRequest(String url, String ua) {
		Request.Builder builder = new Request.Builder().url(url);
		UserAgentPool.applyBrowserHeaders(builder, ua, url);
		String lang = acceptLanguage();
		// ponytail: 当前无子类覆写 acceptLanguage,此分支为未来扩展保留；header() 会替换默认中文,避免重复字段
		if (!DEFAULT_ACCEPT_LANGUAGE.equals(lang)) {
			builder.header("Accept-Language", lang);
		}
		return builder.get().build();
	}

	/** 构建搜索引擎 URL(子类实现,通常委托 {@link #buildUrlWithQuery} 拼装) */
	protected abstract String buildUrl(String query);

	/** 解析 SERP HTML 为搜索结果列表(子类调用对应 Parser) */
	protected abstract List<SearchResult> parse(String body);

	/**
	 * HTTP 错误状态码分类(基类模板,子类无需覆写)。
	 * <p>
	 * 按 401/403 → 拒绝访问、429 → 限流、5xx → 服务异常、其他 → 搜索失败 分支抛出对应异常, 文案由
	 * {@link #engineDisplayName()} 拼接。 子类只需实现 {@link #newException(String)} 和
	 * {@link #engineDisplayName()}(可选覆写 {@link #blockedException(String)})。
	 * </p>
	 */
	public final void classifyHttpError(int code, String url) {
		String name = engineDisplayName();
		if (code == 403 || code == 401) {
			throw blockedException(name + "拒绝访问（HTTP " + code + "）");
		}
		if (code == 429) {
			throw blockedException(name + "限流（HTTP 429）");
		}
		if (code >= 500) {
			throw blockedException(name + "服务异常（HTTP " + code + "）");
		}
		throw newException(name + "搜索失败：HTTP " + code + "（URL: " + url + "）");
	}

	/**
	 * 构建 SERP URL(基类工具方法,子类 {@link #buildUrl} 委托调用)。
	 * <p>
	 * 统一 baseUrl 解析与校验,消除 4 个子类重复样板。 查询参数顺序由 {@link Map} 迭代顺序决定, 搜索引擎按 key 解析无影响。
	 * </p>
	 * @param baseUrl 引擎配置的 base URL(如 {@code https://www.baidu.com/s})
	 * @param params 查询参数键值对
	 * @return 完整请求 URL
	 */
	protected final String buildUrlWithQuery(String baseUrl, Map<String, String> params) {
		HttpUrl base = HttpUrl.parse(baseUrl);
		if (base == null) {
			throw new IllegalStateException(engineDisplayName() + " base-url 配置无效: " + baseUrl);
		}
		HttpUrl.Builder builder = base.newBuilder();
		params.forEach(builder::addQueryParameter);
		return builder.build().toString();
	}

	/** 引擎中文显示名(如"百度"、"必应"),用于异常消息和配置校验 */
	protected abstract String engineDisplayName();

	/** 创建普通异常(default 分支),子类返回对应引擎的异常类型 */
	protected abstract RuntimeException newException(String message);

	/**
	 * 创建封锁类异常(401/403/429/5xx)。
	 * <p>
	 * 默认等于 {@link #newException(String)}。 配置驱动的 {@code SerpSearchEngine} 覆写返回
	 * {@link SerpSearchException}(reason=BLOCKED) 以保留语义区分。
	 * </p>
	 */
	protected RuntimeException blockedException(String message) {
		return newException(message);
	}

	/**
	 * User-Agent(从各引擎配置读取)。
	 * <p>
	 * 返回 blank 时启用基类内置 UA 池轮换;返回非 blank 时固定使用(向后兼容)。
	 * </p>
	 */
	protected abstract String userAgent();

	/** 日志前缀(如 BAIDU/BING/SOGOU/SO360) */
	protected abstract String logPrefix();

	/** Accept-Language(默认中文优先,子类可覆写为其他语言偏好) */
	protected String acceptLanguage() {
		return DEFAULT_ACCEPT_LANGUAGE;
	}

}
