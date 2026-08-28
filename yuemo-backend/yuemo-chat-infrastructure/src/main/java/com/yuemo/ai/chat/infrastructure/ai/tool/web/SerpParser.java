package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig;

/**
 * 配置驱动的通用 SERP HTML 解析器(基于 {@link AbstractSerpParser})。
 * <p>
 * 替代原 {@code BaiduSearchParser}/{@code BingSearchParser}/{@code SogouSearchParser}/{@code So360SearchParser}
 * 四个独立解析器。所有引擎差异通过 {@link SerpEngineConfig} 表达,本类按配置内容统一处理:
 * <ul>
 * <li>{@link #classifyExtra(Document)}: 检测 {@link SerpEngineConfig#extraBlockSelectors()} 列表,
 * 命中任一即抛 {@link SerpSearchException}(reason=TIMEOUT),取代原百度超时页检测硬编码</li>
 * <li>{@link #resolveCanonicalUrl(Element)}: 读取 {@link SerpEngineConfig#canonicalUrlAttribute()} 属性,
 * 取得 canonical URL 避开引擎重定向(如百度 {@code mu}、360 {@code data-mdurl}),
 * 取代原百度/360 各自覆写的硬编码逻辑</li>
 * </ul>
 * </p>
 *
 * <p>
 * 解析流程继承 {@link AbstractSerpParser#parse(String)} 模板方法,本类仅覆写两个 hook:
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["parse(html) 继承模板方法"] --> B["classifyDocument 验证码检测"]
 *     B --> C["classifyExtra hook 覆写"]
 *     C --> D{"extraBlockSelectors 命中?"}
 *     D -- 是 --> E["抛 SerpSearchException(reason=TIMEOUT)"]
 *     D -- 否 --> F["parseResults 结果块抓取"]
 *     F --> G["parseItem 逐条解析"]
 *     G --> H["resolveCanonicalUrl hook 覆写"]
 *     H --> I{"canonicalUrlAttribute 配置非空?"}
 *     I -- 是 --> J["读属性值,http/https 开头则返回"]
 *     I -- 否 --> K["返回 null,用 href"]
 *     J --> L["继续摘要提取/广告过滤/去重"]
 *     K --> L
 * ```
 * @formatter:on
 */
final class SerpParser extends AbstractSerpParser {

	/** 引擎配置(提供 selectors + extraBlockSelectors + canonicalUrlAttribute) */
	private final SerpEngineConfig config;

	/**
	 * 构造解析器。
	 * @param config 引擎配置
	 */
	SerpParser(SerpEngineConfig config) {
		super(config.selectors(), message -> new SerpSearchException(SerpSearchException.Reason.CAPTCHA, message));
		this.config = config;
	}

	/**
	 * 额外页面状态检测:遍历 {@link SerpEngineConfig#extraBlockSelectors()} 列表, 命中任一即抛
	 * {@link SerpSearchException}(reason=TIMEOUT)。
	 * <p>
	 * 取代原 {@code BaiduSearchParser.classifyExtra} 检测 {@code button.timeout-button}
	 * 的硬编码逻辑, 现在通过配置表达,任何引擎都可声明自己的额外屏蔽选择器。
	 * </p>
	 */
	@Override
	protected void classifyExtra(Document doc) {
		List<String> extraBlockSelectors = config.extraBlockSelectors();
		if (extraBlockSelectors == null || extraBlockSelectors.isEmpty()) {
			return;
		}
		for (String selector : extraBlockSelectors) {
			if (!doc.select(selector).isEmpty()) {
				throw new SerpSearchException(SerpSearchException.Reason.TIMEOUT,
						config.displayName() + "搜索超时(命中 extra-block 选择器: " + selector + ")");
			}
		}
	}

	/**
	 * canonical URL 解析:读取 {@link SerpEngineConfig#canonicalUrlAttribute()} 属性的值。
	 * <p>
	 * 取代原 {@code BaiduSearchParser.resolveCanonicalUrl} 取 {@code mu} 属性、
	 * {@code So360SearchParser.resolveCanonicalUrl} 取 {@code data-mdurl} 属性的硬编码逻辑。
	 * 现在通过配置表达,任何引擎都可声明自己的 canonical URL 属性名。
	 * </p>
	 * <p>
	 * 实现细节: 属性可能在三个位置——结果块容器上(如百度 {@code mu} 在 {@code .c-container} 上)、 a 标签上(如 360
	 * {@code data-mdurl} 在 {@code <a>} 上, a 是 item 的后代)、 或 item 自身。 查找顺序: item 自身 → 后代(用
	 * {@code selectFirst([attr])}) → 祖先(用 {@code closest([attr])}), 命中任一即返回。 仅返回
	 * http/https 开头的绝对 URL。
	 * </p>
	 */
	@Override
	protected String resolveCanonicalUrl(Element item) {
		String attr = config.canonicalUrlAttribute();
		if (attr == null || attr.isBlank()) {
			return null;
		}
		String value = item.attr(attr).strip();
		if (value.isEmpty()) {
			// 属性可能在后代元素上(如 360 data-mdurl 在 a 标签上, a 是 item 的子节点)
			Element descendant = item.selectFirst("[" + attr + "]");
			if (descendant != null) {
				value = descendant.attr(attr).strip();
			}
		}
		if (value.isEmpty()) {
			// 属性也可能在祖先容器上(如 百度 mu 在 .c-container 上)
			Element host = item.closest("[" + attr + "]");
			if (host != null) {
				value = host.attr(attr).strip();
			}
		}
		if (value.startsWith("http://") || value.startsWith("https://")) {
			return value;
		}
		return null;
	}

}
