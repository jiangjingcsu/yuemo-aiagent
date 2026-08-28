package com.yuemo.ai.chat.infrastructure.ai.tool.executor.webfetch;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.webfetch.WebFetchDecision;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.filter.WebContentFilterPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WebFetchOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.RefreshableHttpClient;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.UserAgentPool;

import lombok.extern.slf4j.Slf4j;
import okhttp3.Request;
import okhttp3.Response;

/**
 * WebFetch 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link WebFetchDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.webfetch.WebFetchToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配 {@link WebFetchDecision.FetchUrl} 子类型， 执行 HTTP 抓取、SSRF
 * 深层防护（DNS 解析内网检查）、HTML 解析与格式转换。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（HTTP 请求、DNS 解析、HTML 解析），不含任何领域决策逻辑
 * （url 非空、协议白名单、format 取值、timeout 范围校验已在 domain 层完成）。 决策层已做协议白名单校验
 * （拒绝 file://、ftp://），本类补齐 DNS 解析后的内网地址检查（深层 SSRF 防护，因 InetAddress.getAllByName
 * 是阻塞 IO，必须放 executor）。
 * </p>
 *
 * <p>
 * 通过继承 {@link RefreshableHttpClient} 支持 {@code yuemo.tools.web.fetch.timeout-ms} 热更新与
 * {@code @PreDestroy} 资源清理，无需自行管理 client 重建与销毁。
 * </p>
 *
 * <p>
 * <b>反爬伪装</b>：与 {@code WebSearchToolExecutor} 共享 {@link UserAgentPool}，每次请求随机选一个
 * Chrome/Edge UA + 委托 {@link UserAgentPool#applyBrowserHeaders} 补全 Client Hints、Sec-Fetch-*、Referer
 * 等浏览器导航请求头，避免裸 UA 被站点反爬识别。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(FetchUrl, ctx)"] --> B["SSRF 深层检查(DNS 解析内网)"]
 *     B --> C{"通过?"}
 *     C -- 否 --> R["返回错误:拒绝内网"]
 *     C -- 是 --> D["解析 timeout(覆盖配置)"]
 *     D --> E["OkHttp GET 抓取"]
 *     E --> F{"HTTP 成功?"}
 *     F -- 否 --> R2["返回 HTTP 错误"]
 *     F -- 是 --> G["读取响应体(限制 maxBytes)"]
 *     G --> H{"format=html?"}
 *     H -- 是 --> K["直接返回原始 HTML"]
 *     H -- 否 --> I{"filter!=none?"}
 *     I -- 是 --> J["内容过滤(pruning/bm25) 回退原文若空"]
 *     J --> L["format: markdown/text 转换"]
 *     I -- 否 --> L
 *     K --> M["返回 ToolExecutionResult(text, WebFetchOutput(filter))"]
 *     L --> M
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class WebFetchToolExecutor extends RefreshableHttpClient implements ToolExecutor<WebFetchDecision> {

	/** HTML 中需要移除的无关标签（脚本、样式、导航等） */
	private static final Set<String> REMOVE_TAGS = Set.of("script", "style", "noscript", "iframe", "nav", "footer",
			"header", "aside", "svg", "form", "button");

	/** RFC 6598 运营商级 NAT 网段 100.64.0.0/10 第一字节 */
	private static final int CGNAT_FIRST_OCTET = 100;

	/** RFC 6598 运营商级 NAT 网段 100.64.0.0/10 第二字节下限 */
	private static final int CGNAT_SECOND_OCTET_MIN = 64;

	/** RFC 6598 运营商级 NAT 网段 100.64.0.0/10 第二字节上限 */
	private static final int CGNAT_SECOND_OCTET_MAX = 127;

	/** 配置缺失时的过滤兜底默认值（与 application.yml 的 web.fetch.filter 默认一致） */
	private static final ToolConfigPort.Web.Fetch.Filter DEFAULT_FILTER = new ToolConfigPort.Web.Fetch.Filter("none",
			new ToolConfigPort.Web.Fetch.Filter.Pruning(0.48, "fixed", 0),
			new ToolConfigPort.Web.Fetch.Filter.Bm25(1.0, 10), 20_000);

	/** 按策略名索引的内容过滤器（pruning/bm25 Bean 集合，由 Spring 构造注入） */
	private final Map<String, WebContentFilterPort> filterRegistry;

	public WebFetchToolExecutor(List<WebContentFilterPort> filters) {
		Map<String, WebContentFilterPort> registry = new HashMap<>();
		for (WebContentFilterPort filter : filters) {
			registry.put(filter.name(), filter);
		}
		this.filterRegistry = Map.copyOf(registry);
	}

	@Override
	public ToolType supportType() {
		return ToolType.WEB_FETCH;
	}

	/**
	 * 执行网页抓取决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link WebFetchDecision} 的 sealed 子类型，编译期保证覆盖所有情况。 Decision
	 * 自携带 {@code url}/{@code format}/{@code timeout}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 url/format/timeout）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(WebFetchDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case WebFetchDecision.FetchUrl f -> fetchUrl(f, ctx);
		};
	}

	/**
	 * 抓取指定 URL 的网页内容并按 format 转换。
	 * @param d 抓取决策（携带 url/format/timeout）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 WebFetchOutput 结构化数据；失败路径短路不携带 structured）
	 */
	private ToolExecutionResult fetchUrl(WebFetchDecision.FetchUrl d, ToolExecutionContext ctx) {
		ToolConfigPort.Web.Fetch fetchCfg = ctx.toolConfigPort().web().fetch();
		log.info("[WEB_FETCH] url={} format={}", d.url(), d.format());

		// 1. SSRF 深层防护：DNS 解析后检查内网/保留地址（决策层已做协议白名单校验）
		String ssrfError = checkSsrf(d.url(), fetchCfg);
		if (ssrfError != null) {
			// SSRF 拒绝属于权限拒绝（PERMISSION_DENIED），失败不带 structured
			return ToolExecutionResult.failure(ToolResultCode.PERMISSION_DENIED, ssrfError);
		}

		// 2. 解析本次请求超时（LLM 传入 timeout 覆盖配置默认值）
		int timeoutMs = d.timeout() != null ? d.timeout() : fetchCfg.timeoutMs();
		long maxBytes = fetchCfg.maxBytes();

		// 3. 构造请求：从 UserAgentPool 随机选 UA + 委托 applyBrowserHeaders 补全浏览器伪装头
		// （UA 池轮换 + Client Hints + Sec-Fetch-* + Referer），与 WebSearch 工具共享同一套防反爬逻辑
		String ua = UserAgentPool.random();
		Request request = UserAgentPool.applyBrowserHeaders(new Request.Builder().url(d.url()), ua, d.url())
			.get()
			.build();

		try (Response response = currentHttpClient(timeoutMs, fetchCfg.connectTimeoutCapMs()).newCall(request)
			.execute()) {
			String contentType = response.header("Content-Type", "");
			if (!response.isSuccessful()) {
				// HTTP 错误码（4xx/5xx）属于执行失败（EXECUTION_FAILED），失败不带 structured
				return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
						"HTTP " + response.code() + " " + response.message() + "（URL: " + d.url() + "）");
			}
			// 按字节读取响应体，再按 Content-Type charset 解码（默认 UTF-8），避免非 UTF-8 编码乱码
			byte[] bodyBytes = response.body() != null ? response.body().bytes() : new byte[0];
			Charset charset = parseCharset(contentType);
			String body = new String(bodyBytes, charset);
			// 按字节截断到 maxBytes，再重新解码为字符串，避免按字符截断破坏多字节字符
			if (bodyBytes.length > maxBytes) {
				byte[] truncated = Arrays.copyOf(bodyBytes, (int) maxBytes);
				body = new String(truncated, charset) + "\n... (内容已截断，原始大小 " + bodyBytes.length + " 字节)";
			}

			// 4. 内容过滤（入口瘦身，对齐 crawl4ai）：format=html 原样返回不生效；
			// 否则按 filter 策略（LLM 显式传值优先，配置 defaultStrategy 兜底）过滤后转 markdown/text
			String filterName = resolveFilter(d.filter(), fetchCfg);
			ToolConfigPort.Web.Fetch.Filter filterCfg = fetchCfg.filter() != null ? fetchCfg.filter() : DEFAULT_FILTER;
			String prefix = "";
			String bodyToConvert = body;
			if (!"html".equals(d.format()) && !"none".equals(filterName)) {
				WebContentFilterPort filter = filterRegistry.get(filterName);
				if (filter != null) {
					String fitted = filter.filter(body, d.query(), filterCfg);
					if (fitted == null || fitted.isBlank()) {
						// 过滤为空回退原文，避免 LLM 拿不到内容
						log.warn("[WEB_FETCH] filter={} 过滤结果为空，回退原文 url={}", filterName, d.url());
						filterName = "none";
					}
					else {
						bodyToConvert = fitted;
						prefix = "> 内容已按 " + filterName + " 策略过滤（raw " + body.length() + " → fit " + fitted.length()
								+ " 字符）\n\n";
					}
				}
				else {
					log.warn("[WEB_FETCH] 未注册的过滤策略={}，跳过过滤 url={}", filterName, d.url());
					filterName = "none";
				}
			}

			String result = switch (d.format()) {
				case "text" -> extractText(bodyToConvert);
				case "html" -> body;
				default -> htmlToMarkdown(bodyToConvert);
			};
			// filter 生效时限制 fit 输出字符上限（防过滤后仍超长，与 maxBytes 抓取上限语义不同）
			if (!"none".equals(filterName) && result.length() > filterCfg.maxFitChars()) {
				result = result.substring(0, filterCfg.maxFitChars()) + "\n... (fit 内容已截断，原始 " + result.length()
						+ " 字符)";
			}
			String finalText = prefix + result;

			return ToolExecutionResult.success(
					new WebFetchOutput(d.url(), d.format(), contentType, finalText.length(), filterName),
					List.of(new ToolTextContent(finalText)));
		}
		catch (IOException e) {
			// IO 错误属于执行失败（EXECUTION_FAILED），失败不带 structured
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "抓取失败: " + e.getMessage());
		}
	}

	/**
	 * 从 Content-Type 头解析 charset，默认 UTF-8。
	 * @param contentType HTTP 响应 Content-Type 头（如 "text/html; charset=gbk"）
	 * @return 解析到的 Charset，解析失败或缺失时返回 UTF-8
	 */
	private static Charset parseCharset(String contentType) {
		if (contentType != null) {
			String[] parts = contentType.toLowerCase(Locale.ROOT).split(";");
			for (String part : parts) {
				String trimmed = part.trim();
				if (trimmed.startsWith("charset=")) {
					String charsetName = trimmed.substring("charset=".length()).replace("\"", "");
					try {
						return Charset.forName(charsetName);
					}
					catch (Exception ignored) {
						// 无效 charset 名，回退到 UTF-8
					}
				}
			}
		}
		return StandardCharsets.UTF_8;
	}

	/**
	 * SSRF 深层防护：解析 URL 主机，拒绝内网/保留地址。
	 * <p>
	 * 决策层（{@code WebFetchToolPolicy}）已做协议白名单校验（仅 http/https）与 host 非空检查， 本方法补齐 DNS
	 * 解析后的内网地址检查，因 {@code InetAddress.getAllByName} 是阻塞 IO，必须放 executor。
	 * </p>
	 * <p>
	 * ponytail: 采用 DNS 解析后检查 InetAddress 的方式，简单有效；天花板是无法防御 DNS Rebinding（解析时合法、
	 * 连接时被改指向内网），如需更强防护需在 OkHttp 的 Dns 接口实现中校验。当前场景（LLM 工具调用）下足够。
	 * </p>
	 * @param url 待校验的 URL（已通过决策层协议白名单校验）
	 * @param fetchCfg fetch 配置（读取 ssrfBlockedHosts）
	 * @return 拒绝原因字符串，null 表示通过
	 */
	private String checkSsrf(String url, ToolConfigPort.Web.Fetch fetchCfg) {
		URI uri;
		try {
			uri = new URI(url);
		}
		catch (URISyntaxException e) {
			return "URL 格式无效: " + e.getMessage();
		}

		String host = uri.getHost();
		if (host == null || host.isBlank()) {
			return "URL 缺少有效主机名";
		}

		// 域名形式的主机名直接拒绝已知内网字面量（运行时从 ToolConfigPort 读取生效黑名单）
		String hostLower = host.toLowerCase(Locale.ROOT);
		if (fetchCfg.ssrfBlockedHosts().contains(hostLower)) {
			return "拒绝访问内网/保留主机: " + host;
		}

		// 解析所有 IP（含 IPv6），任一落在内网段即拒绝
		InetAddress[] addrs;
		try {
			addrs = InetAddress.getAllByName(host);
		}
		catch (UnknownHostException e) {
			return "无法解析主机名: " + host;
		}
		for (InetAddress addr : addrs) {
			if (isInternalAddress(addr)) {
				return "主机 " + host + " 解析到内网/保留地址 " + addr.getHostAddress() + "，已拒绝";
			}
		}
		return null;
	}

	/**
	 * 判断 InetAddress 是否为内网/保留地址（IPv4 + IPv6）。
	 */
	private static boolean isInternalAddress(InetAddress addr) {
		return addr.isAnyLocalAddress() // 0.0.0.0 / ::
				|| addr.isLoopbackAddress() // 127.0.0.0/8 / ::1
				|| addr.isLinkLocalAddress() // 169.254.0.0/16 / fe80::/10
				|| addr.isSiteLocalAddress() // 10/8、172.16/12、192.168/16
				|| addr.isMulticastAddress() // 224.0.0.0/4 / ff00::/8
				|| isCarrierGradeNat(addr); // 100.64.0.0/10
	}

	/**
	 * 识别 RFC 6598 运营商级 NAT（100.64.0.0/10），InetAddress 内置不覆盖。
	 */
	private static boolean isCarrierGradeNat(InetAddress addr) {
		byte[] b = addr.getAddress();
		if (b.length != 4) {
			return false; // 仅 IPv4
		}
		int first = b[0] & 0xFF;
		int second = b[1] & 0xFF;
		return first == CGNAT_FIRST_OCTET && second >= CGNAT_SECOND_OCTET_MIN && second <= CGNAT_SECOND_OCTET_MAX;
	}

	/**
	 * 解析实际生效的过滤策略：LLM 显式传 filter（Policy 已归一化 none/pruning/bm25）优先， 否则用配置 defaultStrategy
	 * 兜底，再兜 none。
	 * @param requested 决策携带的 filter（非 null）
	 * @param fetchCfg fetch 配置（读取 defaultStrategy）
	 * @return 实际生效的策略名（none/pruning/bm25）
	 */
	private String resolveFilter(String requested, ToolConfigPort.Web.Fetch fetchCfg) {
		if (requested != null && !"none".equals(requested)) {
			return requested;
		}
		if (fetchCfg.filter() != null && fetchCfg.filter().defaultStrategy() != null
				&& !"none".equals(fetchCfg.filter().defaultStrategy())) {
			return fetchCfg.filter().defaultStrategy();
		}
		return "none";
	}

	/**
	 * 用 Jsoup 提取纯文本（去除所有标签，保留文本内容）。
	 * @param html HTML 原文
	 * @return 纯文本
	 */
	private String extractText(String html) {
		Document doc = Jsoup.parse(html);
		removeIrrelevantElements(doc);
		return doc.body().text();
	}

	/**
	 * 将 HTML 转换为 Markdown 格式。
	 * <p>
	 * ponytail: 简单实现，只处理常见标签（h1-h6、p、a、ul/ol/li、code/pre、blockquote、strong/em、img、br）。
	 * 天花板：复杂页面（表格、嵌套列表、脚注等）转换不完美，如需高质量转换可引入 flexmark 等重型库。
	 * </p>
	 * @param html HTML 原文
	 * @return Markdown 文本
	 */
	private String htmlToMarkdown(String html) {
		Document doc = Jsoup.parse(html);
		removeIrrelevantElements(doc);
		StringBuilder sb = new StringBuilder(html.length());
		convertNode(doc.body(), sb);
		// 清理多余空行（3+ 连续换行压成 2 个）
		return sb.toString().replaceAll("\n{3,}", "\n\n").strip();
	}

	/**
	 * 移除无关元素（script/style/nav/footer 等）。
	 * @param doc Jsoup Document
	 */
	private void removeIrrelevantElements(Document doc) {
		for (String tag : REMOVE_TAGS) {
			doc.getElementsByTag(tag).remove();
		}
	}

	/**
	 * 递归遍历 DOM 节点，转换为 Markdown。
	 * @param node 当前节点
	 * @param sb 输出缓冲区
	 */
	private void convertNode(Node node, StringBuilder sb) {
		if (node instanceof TextNode textNode) {
			String text = textNode.text().strip();
			if (!text.isEmpty()) {
				sb.append(text);
			}
			return;
		}
		if (!(node instanceof Element el)) {
			return;
		}
		String tag = el.tagName().toLowerCase(Locale.ROOT);
		switch (tag) {
			case "h1", "h2", "h3", "h4", "h5", "h6" -> {
				int level = Integer.parseInt(tag.substring(1));
				sb.append("\n\n").append("#".repeat(level)).append(" ");
				convertChildren(el, sb);
				sb.append("\n\n");
			}
			case "p" -> {
				sb.append("\n\n");
				convertChildren(el, sb);
				sb.append("\n\n");
			}
			case "a" -> {
				String href = el.attr("href");
				sb.append("[");
				convertChildren(el, sb);
				sb.append("](").append(href).append(")");
			}
			case "strong", "b" -> {
				sb.append("**");
				convertChildren(el, sb);
				sb.append("**");
			}
			case "em", "i" -> {
				sb.append("*");
				convertChildren(el, sb);
				sb.append("*");
			}
			case "code" -> {
				sb.append("`");
				convertChildren(el, sb);
				sb.append("`");
			}
			case "pre" -> {
				sb.append("\n\n```\n");
				convertChildren(el, sb);
				sb.append("\n```\n\n");
			}
			case "blockquote" -> {
				StringBuilder inner = new StringBuilder();
				convertChildren(el, inner);
				for (String line : inner.toString().split("\n")) {
					sb.append("> ").append(line).append("\n");
				}
				sb.append("\n");
			}
			case "ul" -> {
				sb.append("\n");
				for (Element li : el.children()) {
					if ("li".equalsIgnoreCase(li.tagName())) {
						sb.append("- ");
						convertChildren(li, sb);
						sb.append("\n");
					}
				}
				sb.append("\n");
			}
			case "ol" -> {
				sb.append("\n");
				int i = 1;
				for (Element li : el.children()) {
					if ("li".equalsIgnoreCase(li.tagName())) {
						sb.append(i++).append(". ");
						convertChildren(li, sb);
						sb.append("\n");
					}
				}
				sb.append("\n");
			}
			case "img" -> {
				String src = el.attr("src");
				String alt = el.attr("alt");
				sb.append("![").append(alt).append("](").append(src).append(")");
			}
			case "br" -> sb.append("\n");
			case "hr" -> sb.append("\n\n---\n\n");
			default -> convertChildren(el, sb);
		}
	}

	/** 递归处理子节点 */
	private void convertChildren(Element el, StringBuilder sb) {
		for (Node child : el.childNodes()) {
			convertNode(child, sb);
		}
	}

}
