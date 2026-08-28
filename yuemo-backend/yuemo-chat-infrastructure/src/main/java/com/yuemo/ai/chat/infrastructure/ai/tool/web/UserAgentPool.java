package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.Request;

/**
 * 浏览器 User-Agent 池与请求头伪装工具（跨工具共用）。
 * <p>
 * 为 {@link AbstractSearchEngine}（SERP 子引擎：百度/Bing/Sogou/360）、
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.executor.webfetch.WebFetchToolExecutor}、
 * {@link SearXngSearchProvider} 三处共用，统一管理 UA 池轮换、Sec-Ch-Ua 生成、Referer origin 提取、
 * 浏览器导航请求头补全。 商业 API 类（如 {@code BochaSearchProvider}）不接入本类，因其 UA 透明反而利于 API 识别。
 * </p>
 *
 * <p>
 * <b>三层防反爬</b>（由 {@link #applyBrowserHeaders} 一次性补全）：
 * <ol>
 * <li><b>UA 池轮换</b>：每次请求随机选一个 Chrome/Edge on Windows UA，防止单一 UA 被指纹识别</li>
 * <li><b>Client Hints</b>：Sec-Ch-Ua/Sec-Ch-Ua-Mobile/Sec-Ch-Ua-Platform，根据选中 UA 的 Chrome
 * 版本动态生成</li>
 * <li><b>导航请求头</b>：Sec-Fetch-*（document/navigate/same-origin/?1）+
 * Upgrade-Insecure-Requests + Cache-Control + Pragma，伪装成真实 Chrome 浏览器导航请求</li>
 * </ol>
 * </p>
 *
 * <p>
 * ponytail 天花板：只覆盖 Chrome 系桌面 UA，不含 Firefox/Safari/Mobile；Sec-Ch-Ua-Platform 固定
 * "Windows"。 想扩展到其他平台/浏览器需同步调整 Client Hints 生成逻辑。当前场景（LLM 工具抓取公开网页）下足够。
 * </p>
 *
 * <p>
 * <b>不可变性</b>：UA 池为不可变 List，运行时不修改。多线程下 {@link ThreadLocalRandom} 提供无竞争随机数。
 * </p>
 */
public final class UserAgentPool {

	/** Accept 头（伪装成浏览器导航请求，所有调用方共用） */
	private static final String ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8";

	/** 默认 Accept-Language（中文优先） */
	private static final String DEFAULT_ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8";

	/**
	 * 内置 UA 池（桌面 Chrome/Edge on Windows 不同版本）。
	 * <p>
	 * ponytail 天花板：只覆盖 Chrome 系桌面 UA，不含 Firefox/Safari/Mobile。 Sec-Ch-Ua-Platform 固定
	 * "Windows"，Sec-Ch-Ua 根据选中 UA 的 Chrome 版本号动态生成。 想扩展到其他平台/浏览器需同步调整 Client Hints 生成逻辑。
	 * </p>
	 * <p>
	 * 包级可见：供同包测试类（{@code UserAgentPoolTest}）验证「池非空且全部含 Chrome/ 版本号」不变量。
	 * </p>
	 */
	static final List<String> BUILTIN_UA_POOL = List.of(
			"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36",
			"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36",
			"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36",
			"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36 Edg/138.0.0.0",
			"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36 Edg/137.0.0.0");

	/** Chrome 版本号提取正则（从 UA 中取主版本号，用于生成匹配的 Sec-Ch-Ua） */
	static final Pattern CHROME_VERSION_PATTERN = Pattern.compile("Chrome/(\\d+)");

	private UserAgentPool() {
		// 工具类，禁止实例化
	}

	/**
	 * 从内置 UA 池随机选一个 User-Agent。
	 * <p>
	 * 使用 {@link ThreadLocalRandom} 避免多线程竞争。每次调用独立随机，无会话粘性。
	 * </p>
	 * @return 池中随机一个 UA 字符串（始终非 null）
	 */
	public static String random() {
		return BUILTIN_UA_POOL.get(ThreadLocalRandom.current().nextInt(BUILTIN_UA_POOL.size()));
	}

	/**
	 * 根据 UA 中的 Chrome 版本号生成匹配的 Sec-Ch-Ua 头。
	 * <p>
	 * Chrome 138 → {@code "Chromium";v="138", "Not;A=Brand";v="99"}。 UA 不含 Chrome/ 时兜底为
	 * 138。
	 * </p>
	 * @param ua User-Agent 字符串
	 * @return Sec-Ch-Ua 头值
	 */
	public static String buildSecChUa(String ua) {
		Matcher m = CHROME_VERSION_PATTERN.matcher(ua);
		String version = m.find() ? m.group(1) : "138";
		return "\"Chromium\";v=\"" + version + "\", \"Not;A=Brand\";v=\"99\"";
	}

	/**
	 * 从 URL 提取 origin（scheme://host[:port]/），作为 Referer。
	 * <p>
	 * 用于伪装"从同站点首页导航到目标页面"。 端口为非默认值（http 非 80 / https 非 443）时携带端口, 与真实浏览器 Referer 行为一致（如
	 * {@code http://localhost:8080/}）。 URL 解析失败时返回空串。
	 * </p>
	 * @param url 目标 URL
	 * @return origin 字符串（如 {@code https://www.baidu.com/} 或
	 * {@code http://localhost:8080/}），解析失败返回空串
	 */
	public static String originFromUrl(String url) {
		HttpUrl parsed = HttpUrl.parse(url);
		if (parsed == null) {
			return "";
		}
		int port = parsed.port();
		// ponytail: OkHttp HttpUrl.port() 对默认端口返回 80/443,这里判断是否需要显式拼接端口
		boolean defaultPort = parsed.isHttps() ? port == 443 : port == 80;
		return parsed.scheme() + "://" + parsed.host() + (defaultPort ? "" : ":" + port) + "/";
	}

	/**
	 * 一次性补全浏览器导航请求头（UA + Client Hints + Sec-Fetch-* + Referer + Accept + 缓存控制）。
	 * <p>
	 * 调用方在构造 {@link Request.Builder} 后调用本方法补全伪装头，再设置 HTTP 方法与 body。 Accept-Language
	 * 默认中文优先；调用方如需其他语言偏好，可自行追加 {@code Accept-Language} 头覆盖。
	 * </p>
	 * <p>
	 * 请求头分四组：
	 * <ol>
	 * <li>基础伪装：User-Agent + Accept + Accept-Language + Cache-Control + Pragma</li>
	 * <li>Referer：基于目标 URL origin，伪装从同站点首页导航</li>
	 * <li>Sec-Fetch-*：document/navigate/same-origin/?1，伪装浏览器导航请求</li>
	 * <li>Sec-Ch-Ua/Sec-Ch-Ua-Mobile/Sec-Ch-Ua-Platform：Client Hints，根据 UA 的 Chrome
	 * 版本动态生成</li>
	 * </ol>
	 * </p>
	 * @param builder OkHttp Request.Builder（已设置 url）
	 * @param ua 已解析的 User-Agent（建议通过 {@link #random()} 选取，或调用方配置的固定 UA）
	 * @param targetUrl 目标 URL（用于提取 Referer origin；解析失败时不加 Referer）
	 * @return 传入的 builder（链式调用）
	 */
	public static Request.Builder applyBrowserHeaders(Request.Builder builder, String ua, String targetUrl) {
		return builder.addHeader("User-Agent", ua)
			.addHeader("Accept", ACCEPT)
			.addHeader("Accept-Language", DEFAULT_ACCEPT_LANGUAGE)
			.addHeader("Cache-Control", "no-cache")
			.addHeader("Pragma", "no-cache")
			.addHeader("Referer", originFromUrl(targetUrl))
			.addHeader("Upgrade-Insecure-Requests", "1")
			.addHeader("Sec-Fetch-Dest", "document")
			.addHeader("Sec-Fetch-Mode", "navigate")
			.addHeader("Sec-Fetch-Site", "same-origin")
			.addHeader("Sec-Fetch-User", "?1")
			.addHeader("Sec-Ch-Ua", buildSecChUa(ua))
			.addHeader("Sec-Ch-Ua-Mobile", "?0")
			.addHeader("Sec-Ch-Ua-Platform", "\"Windows\"");
	}

}
