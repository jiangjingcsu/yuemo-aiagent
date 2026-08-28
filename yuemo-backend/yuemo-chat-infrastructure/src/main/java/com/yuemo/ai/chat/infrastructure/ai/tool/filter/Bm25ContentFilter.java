package com.yuemo.ai.chat.infrastructure.ai.tool.filter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.filter.WebContentFilterPort;

import lombok.extern.slf4j.Slf4j;

/**
 * WebFetch 内容过滤：BM25 相关性过滤（对齐 crawl4ai BM25ContentFilter）。
 * <p>
 * 把 body 切成有序文本块，用户 query（缺失时用页面元数据 title/h1/meta/首段兜底）作为检索词， 对每块做 BM25
 * 打分并按优先级标签权重放大，保留高于阈值且与原序一致的块，最后去重 + topK 截断。 输出仍是干净 HTML 片段，由 executor 丢给现有
 * {@code htmlToMarkdown}/{@code extractText}。
 * </p>
 *
 * <p>
 * ponytail: BM25Okapi 手写实现（约 60 行），标准库无此能力、为单页过滤引入 Lucene 依赖不值。 天花板：文档集为 单页全部块（无跨页 IDF
 * 统计），对单页过滤足够；中文用「空白分词 + CJK 单字补充」兜底，效果弱于真正的分词器，中文长文 场景建议优先 {@code pruning}。
 * </p>
 */
@Component
@Slf4j
public class Bm25ContentFilter implements WebContentFilterPort {

	/** 过滤策略名 */
	public static final String STRATEGY = "bm25";

	/** BM25 参数 k1（词频饱和） */
	private static final double K1 = 1.5;

	/** BM25 参数 b（文档长度归一化） */
	private static final double B = 0.75;

	/** 默认相关度阈值（对齐 crawl4ai 默认 1.0） */
	private static final double DEFAULT_THRESHOLD = 1.0;

	/** 默认保留分块数上限（防过滤后合并过大） */
	private static final int DEFAULT_TOP_K = 10;

	/** 单词切分（字母/数字连续段，兼容 CJK 单字） */
	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

	/** 英文停用词（对齐 crawl4ai clean_tokens 的常见停用词） */
	private static final Set<String> STOP_WORDS = Set.of("the", "a", "an", "and", "or", "but", "of", "in", "on", "at",
			"to", "for", "with", "is", "are", "was", "were", "be", "been", "it", "this", "that", "as", "by", "from",
			"we", "you", "your", "our", "their", "i", "not", "no", "so", "if", "then", "than", "about", "using", "use",
			"used", "which", "what", "when", "where", "how", "can", "will", "would", "should", "may", "might");

	/** 优先级标签权重（对齐 crawl4ai priority_tags） */
	private static final Map<String, Double> PRIORITY_TAGS = Map.ofEntries(Map.entry("h1", 5.0), Map.entry("h2", 4.0),
			Map.entry("h3", 3.0), Map.entry("title", 4.0), Map.entry("strong", 2.0), Map.entry("b", 1.5),
			Map.entry("em", 1.5), Map.entry("blockquote", 2.0), Map.entry("code", 2.0), Map.entry("pre", 1.5),
			Map.entry("th", 1.5));

	/** 参与分块的块级标签（对齐 crawl4ai extract_text_chunks 的块切分语义） */
	private static final String BLOCK_SELECTOR = "p,h1,h2,h3,h4,h5,h6,li,td,th,blockquote,pre,dt,dd";

	/** 页面元数据兜底时的首段最小长度（对齐 crawl4ai 150 字符） */
	private static final int FALLBACK_PARAGRAPH_MIN = 150;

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
		Element body = doc.body();
		if (body == null) {
			return "";
		}
		// 1. 提取有序文本块
		List<TextBlock> blocks = extractBlocks(body);
		if (blocks.isEmpty()) {
			return "";
		}
		// 2. query 兜底：用户未给时用页面元数据
		String effectiveQuery = (query == null || query.isBlank()) ? extractPageQuery(doc, body) : query;
		List<String> queryTokens = tokenize(effectiveQuery);
		if (queryTokens.isEmpty()) {
			return "";
		}
		// 3. 解析阈值参数（配置缺省从 yml 兜底，本处再兜一层默认值）
		double threshold = cfg.bm25() != null && cfg.bm25().threshold() != null ? cfg.bm25().threshold()
				: DEFAULT_THRESHOLD;
		int topK = cfg.bm25() != null && cfg.bm25().topK() != null ? cfg.bm25().topK() : DEFAULT_TOP_K;

		// 4. 每个块视为一篇文档，BM25 打分 × 优先级标签权重
		List<List<String>> corpus = new ArrayList<>(blocks.size());
		for (TextBlock block : blocks) {
			corpus.add(tokenize(block.text()));
		}
		double avgDl = corpus.stream().mapToInt(List::size).average().orElse(1.0);
		List<ScoredBlock> scored = new ArrayList<>(blocks.size());
		for (int i = 0; i < blocks.size(); i++) {
			double bm25 = scoreBm25(queryTokens, corpus.get(i), corpus, avgDl);
			double tagWeight = PRIORITY_TAGS.getOrDefault(blocks.get(i).tag(), 1.0);
			scored.add(new ScoredBlock(blocks.get(i).index(), blocks.get(i), bm25 * tagWeight));
		}

		// 5. 过滤 + 按文档原序排序 + 去重 + topK 截断
		List<ScoredBlock> selected = scored.stream()
			.filter(s -> s.score() >= threshold)
			.sorted(Comparator.comparingInt(ScoredBlock::index))
			.toList();
		Set<String> seenTexts = new HashSet<>();
		StringBuilder sb = new StringBuilder();
		int kept = 0;
		for (ScoredBlock s : selected) {
			if (kept >= topK) {
				break;
			}
			if (seenTexts.add(s.block().text())) {
				sb.append(s.block().element().outerHtml());
				kept++;
			}
		}
		log.debug("[WEB_FILTER] bm25 完成: 分块={}, 保留={}, topK={}", blocks.size(), kept, topK);
		return sb.toString();
	}

	/**
	 * BM25Okapi 打分（query 与单篇文档）。
	 * <p>
	 * idf = ln(1 + (N - df + 0.5) / (df + 0.5))，tf 归一化用 k1/b 标准公式。
	 * </p>
	 */
	private double scoreBm25(List<String> queryTokens, List<String> docTokens, List<List<String>> corpus,
			double avgDl) {
		int n = corpus.size();
		int dl = docTokens.size();
		Map<String, Long> tf = new HashMap<>();
		for (String t : docTokens) {
			tf.merge(t, 1L, Long::sum);
		}
		double score = 0;
		// 同一 query 内去重计分（避免重复词拉高分数）
		for (String term : new LinkedHashSet<>(queryTokens)) {
			long df = 0;
			for (List<String> d : corpus) {
				if (d.contains(term)) {
					df++;
				}
			}
			double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
			long f = tf.getOrDefault(term, 0L);
			if (f == 0) {
				continue;
			}
			double numerator = f * (K1 + 1);
			double denominator = f + K1 * (1 - B + B * dl / avgDl);
			score += idf * numerator / denominator;
		}
		return score;
	}

	/**
	 * 提取 body 的有序文本块（按文档顺序，保留元素引用与标签名）。
	 */
	private List<TextBlock> extractBlocks(Element body) {
		List<TextBlock> blocks = new ArrayList<>();
		int index = 0;
		for (Element el : body.select(BLOCK_SELECTOR)) {
			String text = el.text().trim();
			if (text.isEmpty()) {
				continue;
			}
			blocks.add(new TextBlock(index++, text, el.tagName().toLowerCase(Locale.ROOT), el));
		}
		return blocks;
	}

	/**
	 * 页面元数据兜底 query（对齐 crawl4ai extract_page_query）：title → h1 → meta
	 * keywords/description → 首个 >150 字符段落。
	 */
	private String extractPageQuery(Document doc, Element body) {
		List<String> parts = new ArrayList<>();
		if (doc.title() != null && !doc.title().isBlank()) {
			parts.add(doc.title().trim());
		}
		Element h1 = doc.selectFirst("h1");
		if (h1 != null && !h1.text().isBlank()) {
			parts.add(h1.text().trim());
		}
		for (String name : List.of("keywords", "description")) {
			Element meta = doc.selectFirst("meta[name=" + name + "]");
			if (meta != null && !meta.attr("content").isBlank()) {
				parts.add(meta.attr("content").trim());
			}
		}
		if (parts.isEmpty()) {
			for (Element p : body.select("p")) {
				if (p.text().length() > FALLBACK_PARAGRAPH_MIN) {
					parts.add(p.text().substring(0, FALLBACK_PARAGRAPH_MIN));
					break;
				}
			}
		}
		return String.join(" ", parts);
	}

	/**
	 * 分词：小写 → 字母/数字连续段 → 去停用词 → CJK 段补充单字（中文分词兜底）。
	 */
	private List<String> tokenize(String text) {
		if (text == null || text.isBlank()) {
			return List.of();
		}
		List<String> tokens = new ArrayList<>();
		Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
		while (m.find()) {
			String word = m.group();
			if (STOP_WORDS.contains(word)) {
				continue;
			}
			tokens.add(word);
			// CJK 无空白分隔，补充单字使 query 与 doc 能按单字对齐
			for (int i = 0; i < word.length(); i++) {
				char c = word.charAt(i);
				if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
					tokens.add(String.valueOf(c));
				}
			}
		}
		return tokens;
	}

	/** 文本块（文档序索引 + 文本 + 标签名 + 元素引用） */
	private record TextBlock(int index, String text, String tag, Element element) {
	}

	/** 打分结果（块 + 调整后分数） */
	private record ScoredBlock(int index, TextBlock block, double score) {
	}

}
