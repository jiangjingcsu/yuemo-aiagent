package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * SERP HTML 解析器基类（无网络 I/O，纯字符串 → List&lt;SearchResult&gt;）。
 * <p>
 * 参考 OpenSerp 各引擎 {@code parse_html.go} 的通用模式：页面状态分类 → 多选择器合并抓取结果块 →
 * 逐条多级 fallback 提取字段 → 去重重排 rank。 子类只需提供 {@link ToolConfigPort.Web.Search.SerpEngineConfig.SerpSelectors}
 * 选择器集合和验证码异常工厂, 百度等有特殊逻辑的引擎可覆写 {@link #classifyExtra(Document)} 和
 * {@link #resolveCanonicalUrl(Element)} hook。
 * </p>
 *
 * <p>
 * 解析流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["parse(html)"] --> B["Jsoup.parse(html)"]
 *     B --> C["classifyDocument 页面状态检测"]
 *     C --> D{"验证码?"}
 *     D -- 是 --> E["抛 captchaException"]
 *     D -- 否 --> F["classifyExtra hook（子类扩展检测）"]
 *     F --> G["select(resultBlocks) 合并抓取所有结果块"]
 *     G --> H["逐条 parseItem"]
 *     H --> I{"标题/URL 有效?"}
 *     I -- 否 --> J["跳过"]
 *     I -- 是 --> K["resolveCanonicalUrl hook（百度 mu= 属性等）"]
 *     K --> L["多级 fallback 取摘要"]
 *     L --> M["广告过滤"]
 *     M --> N["去重 + 重排 1..N rank"]
 *     N --> O["返回 List<SearchResult>"]
 * ```
 * @formatter:on
 */
public abstract class AbstractSerpParser {

	/** 选择器集合（各引擎的 DOM CSS 选择器常量,类型为 domain 层 SerpSelectors） */
	protected final ToolConfigPort.Web.Search.SerpEngineConfig.SerpSelectors selectors;

	/** 验证码异常工厂（各引擎抛不同类型的异常） */
	private final Function<String, RuntimeException> captchaExceptionFactory;

	/**
	 * 构造解析器。
	 * @param selectors 各引擎的 CSS 选择器集合
	 * @param captchaExceptionFactory 验证码异常工厂（接收消息字符串，返回对应引擎的异常）
	 */
	protected AbstractSerpParser(ToolConfigPort.Web.Search.SerpEngineConfig.SerpSelectors selectors,
			Function<String, RuntimeException> captchaExceptionFactory) {
		this.selectors = selectors;
		this.captchaExceptionFactory = captchaExceptionFactory;
	}

	/**
	 * 解析 SERP HTML 为搜索结果列表。
	 * @param html 搜索结果页 HTML
	 * @return 搜索结果列表（按 SERP 出现顺序，1-based rank）
	 * @throws IllegalArgumentException HTML 为空
	 * @throws RuntimeException 验证码页（由 captchaExceptionFactory 构造）
	 */
	public final List<SearchResult> parse(String html) {
		if (html == null || html.isBlank()) {
			throw new IllegalArgumentException("HTML 内容为空");
		}
		Document doc = Jsoup.parse(html);
		classifyDocument(doc);
		List<SearchResult> raw = parseResults(doc);
		return dedupAndRerank(raw);
	}

	/**
	 * 页面状态分类：验证码检测 + 子类扩展检测。
	 */
	private void classifyDocument(Document doc) {
		if (!doc.select(selectors.captcha()).isEmpty()) {
			throw captchaExceptionFactory.apply("安全验证（验证码页）");
		}
		classifyExtra(doc);
	}

	/**
	 * hook：额外页面状态检测（子类覆写）。
	 * <p>
	 * 默认空实现。配置驱动的 {@code SerpParser} 覆写此方法检测 {@code extraBlockSelectors} 选择器列表, 命中任一即抛
	 * {@link SerpSearchException}(reason=TIMEOUT)。
	 * </p>
	 * @param doc Jsoup 文档
	 */
	protected void classifyExtra(Document doc) {
	}

	/**
	 * 抓取所有结果块并逐条解析字段。
	 */
	private List<SearchResult> parseResults(Document doc) {
		// ponytail: resultBlocks 是 List<String>,Jsoup select 接受逗号分隔的多选择器,合并后一次性抓取保留 DOM
		// 顺序
		String combined = String.join(", ", selectors.resultBlocks());
		Elements items = doc.select(combined);
		List<SearchResult> results = new ArrayList<>(items.size());
		for (Element item : items) {
			SearchResult r = parseItem(item);
			if (r != null) {
				results.add(r);
			}
		}
		return results;
	}

	/**
	 * 解析单个结果块为 {@link SearchResult}。
	 * <p>
	 * 字段提取顺序：标题 → 链接 → canonical URL（hook）→ 摘要多级 fallback → 广告过滤。
	 * </p>
	 * @return 解析成功的结果；标题/URL 无效或为广告时返回 null
	 */
	private SearchResult parseItem(Element item) {
		Element titleTag = item.selectFirst(selectors.title());
		String title = "";
		Element linkTag = null;
		if (titleTag != null) {
			title = titleTag.text().strip();
			Element child = titleTag.selectFirst(selectors.link());
			if (child != null) {
				linkTag = child;
			}
		}
		if (linkTag == null) {
			linkTag = item.selectFirst(selectors.link());
		}
		if (linkTag == null) {
			return null;
		}
		if (title.isEmpty()) {
			title = linkTag.text().strip();
		}
		if (title.isEmpty()) {
			return null;
		}

		// Jsoup absUrl/attr 在属性缺失时返回空串而非 null，故无需判空
		String href = linkTag.absUrl("href");
		if (href.isEmpty()) {
			href = linkTag.attr("href");
		}
		href = href.strip();
		if (href.isEmpty() || "#".equals(href) || href.startsWith("javascript:")) {
			return null;
		}
		// 跳过引擎内部跳转链接（相对路径）
		if (href.startsWith("/")) {
			return null;
		}

		// hook：canonical URL 优先（如百度 mu= 属性避开 baidu.com/link?url= 重定向）
		String canonical = resolveCanonicalUrl(item);
		if (canonical != null && !canonical.isEmpty()) {
			href = canonical;
		}

		String desc = extractDescription(item, title);
		// 广告条目直接跳过：LLM 工具场景不需要广告结果，避免噪音污染上下文
		if (isAd(item)) {
			return null;
		}

		// rank 在 dedupAndRerank 里重新分配，这里先用 0 占位
		return new SearchResult(title, href, desc.isEmpty() ? null : desc, null, 0);
	}

	/**
	 * hook：canonical URL 解析（子类覆写）。
	 * <p>
	 * 配置驱动的 {@code SerpParser} 覆写此方法返回 {@code canonicalUrlAttribute} 属性的值。 默认返回 null（不覆盖
	 * href）。
	 * </p>
	 * @param item 结果块元素
	 * @return canonical URL，或 null 表示不覆盖
	 */
	protected String resolveCanonicalUrl(Element item) {
		return null;
	}

	/**
	 * 摘要提取（多级 fallback）。
	 * <p>
	 * 顺序：DescPrimary 选择器 → DescAlt 列表按序尝试 → item.text() 去掉标题后的剩余。
	 * </p>
	 */
	private String extractDescription(Element item, String title) {
		Element descTag = item.selectFirst(selectors.descPrimary());
		if (descTag != null) {
			String t = descTag.text().strip();
			if (!t.isEmpty()) {
				return t;
			}
		}
		for (String alt : selectors.descAlt()) {
			descTag = item.selectFirst(alt);
			if (descTag != null) {
				String t = descTag.text().strip();
				if (!t.isEmpty()) {
					return t;
				}
			}
		}
		// 兜底：item 全文去掉标题部分
		String full = item.text().strip();
		if (!full.isEmpty() && !title.isEmpty()) {
			String remaining = full.replaceFirst(Pattern.quote(title), "").strip();
			if (!remaining.isEmpty()) {
				return remaining;
			}
		}
		return "";
	}

	/**
	 * 广告判定（任一 AD_MARKERS 命中或文本 marker 命中）。
	 */
	private boolean isAd(Element item) {
		for (String selector : selectors.adMarkers()) {
			if (item.is(selector) || !item.select(selector).isEmpty()) {
				return true;
			}
		}
		Elements spans = item.select("span, i, em");
		for (Element span : spans) {
			String text = span.text().strip();
			if (selectors.adTextMarkers().contains(text)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 去重并重新分配 1..N rank。
	 * <p>
	 * 参考 OpenSerp {@code DeduplicateResults}：按 url 去重（保留首次出现）， 然后 1-based 重排 rank。
	 * </p>
	 */
	private List<SearchResult> dedupAndRerank(List<SearchResult> raw) {
		Map<String, SearchResult> dedup = new LinkedHashMap<>(raw.size());
		for (SearchResult r : raw) {
			String key = r.url();
			if (key == null || key.isEmpty()) {
				continue;
			}
			dedup.putIfAbsent(key, r);
		}
		List<SearchResult> result = new ArrayList<>(dedup.size());
		int organicRank = 0;
		for (SearchResult r : dedup.values()) {
			organicRank++;
			// ponytail: SearchResult 是不可变 record，重新构造一份带 rank 的
			result.add(new SearchResult(r.title(), r.url(), r.snippet(), r.content(), organicRank));
		}
		return result;
	}

}
