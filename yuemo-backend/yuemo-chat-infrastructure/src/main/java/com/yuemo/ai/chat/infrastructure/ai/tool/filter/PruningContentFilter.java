package com.yuemo.ai.chat.infrastructure.ai.tool.filter;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.filter.WebContentFilterPort;

import lombok.extern.slf4j.Slf4j;

/**
 * WebFetch 内容过滤：启发式 DOM 剪枝（对齐 crawl4ai PruningContentFilter，零 LLM 调用）。
 * <p>
 * 递归遍历 DOM 树，对每个节点计算「文本密度 + 链接密度 + 标签权重 + class/id 噪声 + 文本长度」的复合评分， 低于阈值 的节点整棵删除；命中
 * {@code preserve} 白名单的节点无条件保留（防误删正文）。
 * </p>
 *
 * <p>
 * 与现有 {@code htmlToMarkdown} 的关系：本过滤器作用于 HTML 层（Jsoup Document），输出仍是干净 HTML 片段， 由
 * executor 丢给现有 {@code htmlToMarkdown}/{@code extractText} 做格式转换，格式出口不变。
 * </p>
 *
 * <p>
 * ponytail: 复刻 crawl4ai {@code _prune_tree}/{@code _compute_composite_score} 的
 * fixed/dynamic 双阈值 与默认参数。天花板：启发式对「低文本密度但有价值的表格页/脚注页」可能误删，靠 preserve 白名单 + 阈值可调 + 过滤为
 * 空回退原文兜底；若未来需要更强效果可引入 LLM 内容过滤（crawl4ai LLMContentFilter），本期不做。
 * </p>
 */
@Component
@Slf4j
public class PruningContentFilter implements WebContentFilterPort {

	/** 过滤策略名 */
	public static final String STRATEGY = "pruning";

	/** 需要整体移除的标签（对齐 crawl4ai excluded_tags） */
	private static final Set<String> EXCLUDED_TAGS = Set.of("nav", "footer", "header", "aside", "script", "style",
			"form", "iframe", "noscript");

	/** class/id 命中即扣分的噪声特征（对齐 crawl4ai negative_patterns） */
	private static final Pattern NEGATIVE_PATTERNS = Pattern
		.compile("nav|footer|header|sidebar|ads|comment|promo|advert|social|share", Pattern.CASE_INSENSITIVE);

	/** 无条件保留的标签白名单（对齐 crawl4ai preserve_tags 思想，防误删正文） */
	private static final Set<String> PRESERVE_TAGS = Set.of("article", "main");

	/** 标签权重（对齐 crawl4ai tag_weights，参与复合评分） */
	private static final Map<String, Double> TAG_WEIGHTS = Map.ofEntries(Map.entry("div", 0.5), Map.entry("p", 1.0),
			Map.entry("article", 1.5), Map.entry("section", 1.0), Map.entry("span", 0.3), Map.entry("li", 0.5),
			Map.entry("ul", 0.5), Map.entry("ol", 0.5), Map.entry("h1", 1.2), Map.entry("h2", 1.1),
			Map.entry("h3", 1.0), Map.entry("h4", 0.9), Map.entry("h5", 0.8), Map.entry("h6", 0.7));

	/** 动态阈值时按标签调整系数（对齐 crawl4ai tag_importance） */
	private static final Map<String, Double> TAG_IMPORTANCE = Map.ofEntries(Map.entry("article", 1.5),
			Map.entry("main", 1.4), Map.entry("section", 1.3), Map.entry("p", 1.2), Map.entry("h1", 1.4),
			Map.entry("h2", 1.3), Map.entry("h3", 1.2), Map.entry("div", 0.7), Map.entry("span", 0.6));

	/** 默认复合评分阈值（fixed，对齐 crawl4ai 默认 0.48） */
	private static final double DEFAULT_THRESHOLD = 0.48;

	/** 默认阈值类型 */
	private static final String DEFAULT_THRESHOLD_TYPE = "fixed";

	/** 默认最小词数阈值（0=不启用，对齐 crawl4ai） */
	private static final int DEFAULT_MIN_WORD_THRESHOLD = 0;

	/** 复合评分权重（对齐 crawl4ai metric_weights） */
	private static final double W_TEXT_DENSITY = 0.4;

	private static final double W_LINK_DENSITY = 0.2;

	private static final double W_TAG_WEIGHT = 0.2;

	private static final double W_CLASS_ID_WEIGHT = 0.1;

	private static final double W_TEXT_LENGTH = 0.1;

	/** class/id 命中噪声特征的扣分 */
	private static final double CLASS_ID_PENALTY = -0.5;

	@Override
	public String name() {
		return STRATEGY;
	}

	@Override
	public String filter(String html, String query, ToolConfigPort.Web.Fetch.Filter cfg) {
		if (html == null || html.isBlank()) {
			return "";
		}
		Document doc = Jsoup.parse(html);
		// 1. 移除 HTML 注释
		doc.getAllElements()
			.stream()
			.flatMap(el -> el.childNodes().stream())
			.filter(Comment.class::isInstance)
			.forEach(node -> node.remove());
		// 2. 移除 excluded 标签（整棵删除）
		for (String tag : EXCLUDED_TAGS) {
			doc.getElementsByTag(tag).forEach(Element::remove);
		}
		Element body = doc.body();
		if (body == null) {
			return "";
		}
		// 3. 解析阈值参数（配置缺省从 yml 兜底，本处再兜一层默认值）
		double threshold = cfg.pruning() != null && cfg.pruning().threshold() != null ? cfg.pruning().threshold()
				: DEFAULT_THRESHOLD;
		String thresholdType = cfg.pruning() != null && cfg.pruning().thresholdType() != null
				? cfg.pruning().thresholdType() : DEFAULT_THRESHOLD_TYPE;
		int minWordThreshold = cfg.pruning() != null && cfg.pruning().minWordThreshold() != null
				? cfg.pruning().minWordThreshold() : DEFAULT_MIN_WORD_THRESHOLD;
		// 4. 递归剪枝
		pruneTree(body, threshold, thresholdType, minWordThreshold);
		// 5. 拼接 body 剩余内容（按文档顺序）
		StringBuilder sb = new StringBuilder();
		for (Element child : body.children()) {
			if (!child.text().isBlank()) {
				sb.append(child.outerHtml());
			}
		}
		log.debug("[WEB_FILTER] pruning 完成: 剩余节点数={}", body.children().size());
		return sb.toString();
	}

	/**
	 * 递归剪枝 DOM 树：评分低于阈值删除，命中 preserve 白名单直接保留（不深入其子树）。
	 */
	private void pruneTree(Element node, double threshold, String thresholdType, int minWordThreshold) {
		if (PRESERVE_TAGS.contains(node.tagName().toLowerCase(Locale.ROOT))) {
			return;
		}
		int textLen = node.text().length();
		int tagLen = node.html().length();
		int linkTextLen = 0;
		for (Element child : node.children()) {
			if ("a".equalsIgnoreCase(child.tagName())) {
				linkTextLen += child.ownText().length();
			}
		}
		double score = compositeScore(node, textLen, tagLen, linkTextLen);

		boolean shouldRemove;
		if (minWordThreshold > 0 && wordCount(node.text()) < minWordThreshold) {
			shouldRemove = true;
		}
		else if ("dynamic".equalsIgnoreCase(thresholdType)) {
			shouldRemove = score < dynamicThreshold(node, threshold, textLen, tagLen, linkTextLen);
		}
		else {
			shouldRemove = score < threshold;
		}

		if (shouldRemove) {
			node.remove();
			return;
		}
		// 未被删除的节点继续深入子节点剪枝
		for (Element child : node.children()) {
			pruneTree(child, threshold, thresholdType, minWordThreshold);
		}
	}

	/**
	 * 复合评分（对齐 crawl4ai {@code _compute_composite_score}）。
	 * <p>
	 * 说明：crawl4ai 对 class_id_weight 取 {@code max(0, score)} 会抹掉负分惩罚， 本实现直接叠加负分 （class/id
	 * 命中噪声特征扣 0.5），使噪声容器的得分实际下降，更符合「扣分」的设计意图。
	 * </p>
	 */
	private double compositeScore(Element node, int textLen, int tagLen, int linkTextLen) {
		double density = tagLen == 0 ? 0 : (double) textLen / tagLen;
		double linkRatio = textLen == 0 ? 0 : (double) linkTextLen / textLen;
		double score = W_TEXT_DENSITY * density + W_LINK_DENSITY * (1 - linkRatio)
				+ W_TAG_WEIGHT * TAG_WEIGHTS.getOrDefault(node.tagName().toLowerCase(Locale.ROOT), 0.5)
				+ W_CLASS_ID_WEIGHT * classIdWeight(node) + W_TEXT_LENGTH * Math.log(textLen + 1);
		return score;
	}

	/**
	 * class/id 噪声权重：命中 negative_patterns 返回扣分，否则 0。
	 */
	private double classIdWeight(Element node) {
		double score = 0;
		if (node.hasAttr("class")) {
			String classes = String.join(" ", node.classNames());
			if (NEGATIVE_PATTERNS.matcher(classes).find()) {
				score += CLASS_ID_PENALTY;
			}
		}
		if (node.hasAttr("id") && NEGATIVE_PATTERNS.matcher(node.id()).find()) {
			score += CLASS_ID_PENALTY;
		}
		return score;
	}

	/**
	 * 动态阈值（对齐 crawl4ai）：按标签重要度、文本占比、链接占比调整基础阈值。
	 */
	private double dynamicThreshold(Element node, double base, int textLen, int tagLen, int linkTextLen) {
		double tagImportance = TAG_IMPORTANCE.getOrDefault(node.tagName().toLowerCase(Locale.ROOT), 0.7);
		double textRatio = tagLen == 0 ? 0 : (double) textLen / tagLen;
		double linkRatio = textLen == 0 ? 1 : (double) linkTextLen / textLen;
		double threshold = base;
		if (tagImportance > 1) {
			threshold *= 0.8;
		}
		if (textRatio > 0.4) {
			threshold *= 0.9;
		}
		if (linkRatio > 0.6) {
			threshold *= 1.2;
		}
		return threshold;
	}

	/** 粗略词数（按空白切分；CJK 无空白时按字符数近似，仅用于 minWordThreshold 兜底） */
	private int wordCount(String text) {
		if (text == null || text.isBlank()) {
			return 0;
		}
		return text.split("\\s+").length;
	}

}
