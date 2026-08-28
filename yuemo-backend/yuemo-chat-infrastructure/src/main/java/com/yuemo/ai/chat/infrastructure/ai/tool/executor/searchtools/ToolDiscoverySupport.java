package com.yuemo.ai.chat.infrastructure.ai.tool.executor.searchtools;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 工具发现查询的纯函数支持集（select:/discover:/裸名/关键词打分共用）。
 * <p>
 * 从 {@code SearchExtraToolsToolExecutor} 抽出的无状态静态工具方法，供 SearchTools 与 SearchExtraTools
 * 两个执行器复用，避免复制同一套分词/打分/解析逻辑。仅含纯函数，不依赖任何 Bean。
 * </p>
 *
 * <p>
 * <b>为什么不直接在 SearchExtraTools 中复用</b>：两个执行器所在包不同（{@code searchextratools} 与
 * {@code searchtools}），且这些方法原为私有静态方法。抽成本类后两个执行器共用同一份实现，消除重复。
 * </p>
 */
public final class ToolDiscoverySupport {

	/** 关键字搜索结果返回上限（对齐 claude-code max_results 默认值） */
	public static final int MAX_RESULTS = 5;

	/** 关键字搜索结果中工具描述的截断长度 */
	public static final int MAX_DESC_LENGTH = 80;

	private ToolDiscoverySupport() {
	}

	/**
	 * 解析逗号分隔的工具名列表（P2：trim + 忽略空白项）。
	 * @param body 前缀后剩余内容（可为空）
	 * @return 去空白后的工具名列表（可能为空）
	 */
	public static List<String> parseNameList(String body) {
		List<String> names = new ArrayList<>();
		if (!body.isBlank()) {
			for (String part : body.split(",")) {
				String name = part.trim();
				if (!name.isBlank()) {
					names.add(name);
				}
			}
		}
		return names;
	}

	/**
	 * 文本分词：按非字母数字分隔符切分后，再做 CamelCase 边界拆分，全部转小写（去重）。
	 * <p>
	 * 如 {@code mcp__slack__send_message} → [mcp, slack, send, message]； {@code WebFetch}
	 * → [web, fetch]；{@code sendMessage} → [send, message]。
	 * </p>
	 * @param text 待分词文本（工具名或查询串）
	 * @return 小写词列表（去重，可能为空）
	 */
	public static List<String> tokenize(String text) {
		if (text == null || text.isBlank()) {
			return List.of();
		}
		Set<String> tokens = new HashSet<>();
		for (String seg : text.split("[^a-zA-Z0-9]+")) {
			if (seg.isBlank()) {
				continue;
			}
			// CamelCase 边界拆分：sendMessage → send | Message；URLParser → URL | Parser
			for (String c : seg.split("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")) {
				String t = c.toLowerCase(Locale.ROOT);
				if (!t.isBlank()) {
					tokens.add(t);
				}
			}
		}
		return new ArrayList<>(tokens);
	}

	/**
	 * 词规范化为空格分隔的小写 token（复用 {@link #tokenize} 的 CamelCase/分隔符拆分）。
	 * <p>
	 * 如 {@code SendMessage} → {@code send message}、{@code mcp__slack} →
	 * {@code mcp slack}。
	 * </p>
	 * @param word 原始词（不含 + / - 前缀）
	 * @return 规范化词；word 无可分词内容时返回空串
	 */
	public static String normalizeTerm(String word) {
		return String.join(" ", tokenize(word));
	}

	/**
	 * 判断工具是否命中单个规范化词（nameText / descLower 子串匹配）。
	 * <p>
	 * nameText 为工具名分词后空格拼接（与规范词同构），descLower 为原始描述小写——命中即视为该词匹配。
	 * </p>
	 * @param nameText 工具名规范化文本
	 * @param descLower 工具描述小写
	 * @param term 规范化词（空格分隔小写 token）
	 * @return true 表示工具在名称或描述中命中该词
	 */
	public static boolean matchesTool(String nameText, String descLower, String term) {
		return nameText.contains(term) || descLower.contains(term);
	}

	/**
	 * 合并两个词列表（去重保序），供操作符模式构造打分词 = required + optional。
	 * @param first 首个列表
	 * @param second 追加列表
	 * @return 去重保序合并结果
	 */
	public static List<String> concatDistinct(List<String> first, List<String> second) {
		Set<String> merged = new LinkedHashSet<>(first);
		merged.addAll(second);
		return new ArrayList<>(merged);
	}

	/**
	 * 描述截断为单行摘要（换行替换为空格，超过 {@link #MAX_DESC_LENGTH} 截断）。
	 * @param desc 原始描述
	 * @return 截断后的单行摘要（可能为空）
	 */
	public static String abbreviate(String desc) {
		String oneLine = desc.replace('\n', ' ').replace('\r', ' ').trim();
		if (oneLine.length() <= MAX_DESC_LENGTH) {
			return oneLine;
		}
		return oneLine.substring(0, MAX_DESC_LENGTH) + "…";
	}

	/**
	 * 高级操作符词组分：required（+ 前缀，AND 过滤）、excluded（- 前缀，NOT 过滤）、optional（无前缀，正常打分）。 各列表元素均为
	 * {@link #normalizeTerm} 规范化后的小写词（空格分隔 token）。
	 */
	public record QueryTerms(List<String> required, List<String> excluded, List<String> optional) {
	}

}