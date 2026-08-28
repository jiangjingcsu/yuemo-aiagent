package com.yuemo.ai.chat.infrastructure.ai.tool.executor.searchtools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.constants.HiddenToolsConstants;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.searchextratools.SearchExtraToolsDecision;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * SearchTools 工具执行器（搜索模式专用，发现工具后动态装载进 tools 数组）。
 * <p>
 * 搜索模式（{@code ToolMode.SEARCH}）下，tools 数组初始只注入核心工具 + SearchTools 本身，
 * 本执行器消费 {@link SearchExtraToolsDecision.SearchTools}（由
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.searchtools.SearchToolsToolPolicy}
 * 决策产生）执行工具发现，并把<b>未加载</b>（非 fixed）的已发现工具经
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#recordDynamicToolNames}
 * 记录为动态工具，编排层在下一轮 LLM 调用前（
 * {@code YuemoToolCallingAdvisor} 的 {@code doBeforeStream}）读取并合并进 tools 数组，
 * 使 LLM <b>直接调用</b>（无需 ExecuteExtraTool 中转）。
 * </p>
 *
 * <p>
 * 支持的查询模式与 SearchExtraTools 一致（复用 {@link ToolDiscoverySupport} 的纯函数）：
 * </p>
 * <ol>
 * <li>{@code select:name1,name2,...}（大小写不敏感）→ 精确选择 + 动态装载</li>
 * <li>裸工具名（fast-path）→ 与 {@code allToolNames()} 精确匹配单工具 + 动态装载</li>
 * <li>其他查询串 → 关键词打分搜索（工具名 + 描述），返回 top-{@value ToolDiscoverySupport#MAX_RESULTS} + 动态装载命中的工具</li>
 * </ol>
 *
 * <p>
 * <b>不返回 schema 的原因（与 HIDDEN 的本质差异）</b>：SEARCH 模式发现工具后经
 * {@code recordDynamicToolNames} 记录，advisor 在下一轮 doBeforeStream 把该工具物化为完整 ToolCallback（含
 * inputSchema）合并进 tools 数组，LLM 直接从 tools 数组拿到 schema。因此 SearchTools 的返回 message 只需告知
 * 「已装载、请直接调用」，无需像 HIDDEN（工具永不进 tools 数组、靠 SearchExtraTools 中转执行）那样在 message 中
 * 下发 schema（HIDDEN 模式下 schema 由 SearchExtraTools 的 {@code select:} 选定结果下发）。
 * </p>
 *
 * <p>
 * <b>与 SearchExtraTools 的差异</b>：SearchExtraTools 只返回发现结果文本，配合 ExecuteExtraTool
 * 中转执行（工具名不进 tools 数组）；本执行器发现后把目标工具记录为动态工具，由 advisor 合并进 tools 数组，
 * LLM 直接 emit 其 tool_use 调用。已加载（fixed）工具本就注入 tools 数组，无需重复装载。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅查注册中心工具名/描述集合（读操作）+ 记录动态工具名（状态写入经回调委托给编排层），
 * 不做文件/网络 IO，不接触领域 ID（sessionId）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(SearchTools, ctx)"] --> B["过滤白名单 allowed"]
 *     B --> C{"select: 前缀?"}
 *     C -- 是 --> D["精确选择 + recordDynamicToolNames"]
 *     C -- 否 --> E{"discover: 前缀?"}
 *     E -- 是 --> F["精确命中返回 schema + recordDynamicToolNames"]
 *     E -- 否 --> G{"裸工具名精确命中?"}
 *     G -- 是 --> H["fast-path + recordDynamicToolNames"]
 *     G -- 否 --> I["关键词打分搜索 + recordDynamicToolNames"]
 *     D --> J["返回提示: 工具已装载, 请直接调用"]
 *     F --> J
 *     H --> J
 *     I --> J
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class SearchToolsToolExecutor implements ToolExecutor<SearchExtraToolsDecision> {

	/** 工具注册中心（查询 allToolNames，select:/fast-path 用） */
	private final ToolRegistry toolRegistry;

	/** 工具回调提供者（关键字搜索遍历内置 + MCP 全量工具，取 name + description 作语料） */
	private final ToolCallbackProvider toolCallbackProvider;

	/**
	 * {@link ToolRegistry}/{@link ToolCallbackProvider} 均用 {@code @Lazy} 注入代理打断构造期循环依赖：
	 * {@code YuemoToolRegistryImpl} 构造时需要 {@code List<ToolExecutor>}（含本执行器），本执行器又依赖它们 （即
	 * {@code YuemoToolRegistryImpl}）。延迟到 {@link #execute} 实际调用时才解析。
	 */
	public SearchToolsToolExecutor(@Lazy ToolRegistry toolRegistry, @Lazy ToolCallbackProvider toolCallbackProvider) {
		this.toolRegistry = toolRegistry;
		this.toolCallbackProvider = toolCallbackProvider;
	}

	@Override
	public ToolType supportType() {
		return ToolType.SEARCH_TOOLS;
	}

	@Override
	public ToolExecutionResult execute(SearchExtraToolsDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case SearchExtraToolsDecision.SearchTools d -> searchTools(d, ctx);
		};
	}

	/**
	 * 执行工具发现 + 动态装载。
	 * <p>
	 * 先过滤当前会话白名单内可发现的工具名，再按查询模式分发（select:/裸名/关键词）， 对发现的<b>未加载</b>工具经
	 * {@code ctx.callbacks().recordDynamicToolNames} 记录为动态工具， 供 advisor 在下一轮合并进 tools 数组。
	 * </p>
	 * @param d 发现决策（携带原始查询串）
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载/允许）
	 * @return 发现结果文本（标记找到并已装载的工具 + 直接调用提示）
	 */
	private ToolExecutionResult searchTools(SearchExtraToolsDecision.SearchTools d, ToolExecutionContext ctx) {
		String rawQuery = d.rawQuery();
		String query = rawQuery == null ? "" : rawQuery.trim();

		// 0. 当前会话白名单内可发现的工具名（与 SearchExtraTools 口径一致）
		Set<String> allowed = toolRegistry.allToolNames()
			.stream()
			.filter(name -> ctx.callbacks().isAllowedTool(name))
			.collect(Collectors.toSet());

		// 1. select: 前缀（P2：大小写不敏感 + 前导 trim）→ 精确选择 + 动态装载
		if (isSelectQuery(query)) {
			return selectTools(query, allowed, ctx);
		}

		// 2. 裸工具名精确匹配（fast-path）
		if (allowed.contains(query)) {
			log.info("[SEARCH_TOOLS] query={} fast-path 命中", query);
			return dynamicLoadResult(List.of(query), List.of(), ctx);
		}

		// 3. 关键词打分搜索
		return keywordSearch(query, ctx);
	}

	/**
	 * 判断查询串是否以 {@code select:} 前缀开头（P2：大小写不敏感）。
	 */
	private static boolean isSelectQuery(String query) {
		return query.regionMatches(true, 0, HiddenToolsConstants.SELECT_PREFIX, 0,
				HiddenToolsConstants.SELECT_PREFIX.length());
	}

	/**
	 * 精确选择：解析 {@code select:name1,name2,...}，逐个校验工具名存在，发现的未加载工具动态装载。
	 * @param query 完整查询串（已确认 select: 前缀）
	 * @param all 当前会话白名单内可发现的工具名
	 * @param ctx 执行上下文
	 * @return 发现结果文本（found + missing + 直接调用提示）
	 */
	private ToolExecutionResult selectTools(String query, Set<String> all, ToolExecutionContext ctx) {
		String body = query.substring(HiddenToolsConstants.SELECT_PREFIX.length()).trim();
		List<String> found = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		for (String name : ToolDiscoverySupport.parseNameList(body)) {
			if (all.contains(name)) {
				found.add(name);
			}
			else {
				missing.add(name);
			}
		}
		log.info("[SEARCH_TOOLS] select: query={} found={} missing={}", query, found, missing);
		return dynamicLoadResult(found, missing, ctx);
	}

	/**
	 * 关键词打分搜索：对 query 分词，对全量工具（内置 + MCP）的名称与描述做子串命中打分，返回
	 * top-{@value ToolDiscoverySupport#MAX_RESULTS}，并动态装载命中的工具。
	 * <p>
	 * 打分与操作符逻辑复用 {@link ToolDiscoverySupport} 的纯函数（语义同 SearchExtraTools）。
	 * </p>
	 * @param query 非 select:、非裸工具名的查询串
	 * @param ctx 执行上下文
	 * @return 发现结果文本（匹配工具名 + 简短描述 + 直接调用提示）
	 */
	private ToolExecutionResult keywordSearch(String query, ToolExecutionContext ctx) {
		QueryTerms terms = parseQueryTerms(query);
		boolean hasOperators = !terms.required().isEmpty() || !terms.excluded().isEmpty();

		Set<String> allNames = toolRegistry.allToolNames();
		List<ToolCallback> allCallbacks = toolCallbackProvider.getTools(allNames);

		String queryLower = query.toLowerCase(Locale.ROOT);
		List<String> queryTokens = ToolDiscoverySupport.tokenize(query);
		List<String> scoringTerms = hasOperators
				? ToolDiscoverySupport.concatDistinct(terms.required(), terms.optional()) : List.of();

		List<ScoredTool> scored = new ArrayList<>();
		for (ToolCallback cb : allCallbacks) {
			String name = cb.getToolDefinition().name();
			if (!ctx.callbacks().isAllowedTool(name)) {
				continue;
			}
			// 已加载工具已注入 tools 数组，LLM 可直接调用，无需动态装载（判定经 isLoadedTool 回调）
			if (ctx.callbacks().isLoadedTool(name)) {
				continue;
			}
			String desc = cb.getToolDefinition().description() == null ? "" : cb.getToolDefinition().description();
			String nameText = String.join(" ", ToolDiscoverySupport.tokenize(name));
			String descLower = desc.toLowerCase(Locale.ROOT);

			if (hasOperators) {
				if (terms.excluded().stream().anyMatch(t -> ToolDiscoverySupport.matchesTool(nameText, descLower, t))) {
					continue;
				}
				if (!terms.required()
					.stream()
					.allMatch(t -> ToolDiscoverySupport.matchesTool(nameText, descLower, t))) {
					continue;
				}
			}

			double score = 0;
			if (hasOperators) {
				for (String t : scoringTerms) {
					if (nameText.contains(t)) {
						score += 2;
					}
					if (descLower.contains(t)) {
						score += 1;
					}
				}
			}
			else if (nameText.contains(queryLower)) {
				score += 5;
			}
			else {
				for (String qt : queryTokens) {
					if (nameText.contains(qt)) {
						score += 2;
					}
				}
			}
			if (hasOperators) {
				// 操作符模式已在上方对 scoringTerms 打分，无需整句命中路径
			}
			else if (descLower.contains(queryLower)) {
				score += 3;
			}
			else {
				for (String qt : queryTokens) {
					if (descLower.contains(qt)) {
						score += 1;
					}
				}
			}
			if (score > 0) {
				scored.add(new ScoredTool(name, desc, score));
			}
		}

		if (scored.isEmpty()) {
			String msg = "未找到与 '" + query + "' 匹配的工具。可先用 " + HiddenToolsConstants.DEFERRED_TOOLS_PROMPT_TAG
					+ " 提示词中的工具名，或使用 " + HiddenToolsConstants.SELECT_PREFIX + "<name> 精确选择。";
			log.info("[SEARCH_TOOLS] query={} 无匹配", query);
			return ToolExecutionResult.successText(msg);
		}

		scored.sort(Comparator.comparing(ScoredTool::score).reversed().thenComparing(ScoredTool::name));
		List<ScoredTool> top = scored.stream().limit(ToolDiscoverySupport.MAX_RESULTS).toList();
		log.info("[SEARCH_TOOLS] keyword query={} matched={}", query, top.stream().map(ScoredTool::name).toList());

		// 动态装载命中的工具名（排序后取 top 的工具名；未加载工具已在上方过滤，命中的均为需装载）。
		// 用 LinkedHashSet 保序（top 按打分倒序）：动态工具按此顺序追加到 tools 数组末尾，顺序稳定才能命中 KV 缓存。
		Set<String> toLoad = new LinkedHashSet<>(top.stream().map(ScoredTool::name).toList());
		ctx.callbacks().recordDynamicToolNames(toLoad);

		StringBuilder sb = new StringBuilder();
		sb.append("已找到 ").append(top.size()).append(" 个匹配工具，并已装载到工具列表:\n");
		for (ScoredTool st : top) {
			sb.append("- ").append(st.name());
			String brief = ToolDiscoverySupport.abbreviate(st.description());
			if (!brief.isEmpty()) {
				sb.append(": ").append(brief);
			}
			sb.append('\n');
		}
		sb.append("请直接调用上述工具（参数见各工具描述）。");
		return ToolExecutionResult.successText(sb.toString());
	}

	/**
	 * 解析查询串为操作符词组分（+ required / - excluded / 无前缀 optional），复用
	 * {@link ToolDiscoverySupport} 的规范化逻辑。
	 * @param query 原始查询串（已 trim）
	 * @return 词组分（均为规范化小写词）
	 */
	private static QueryTerms parseQueryTerms(String query) {
		List<String> required = new ArrayList<>();
		List<String> excluded = new ArrayList<>();
		List<String> optional = new ArrayList<>();
		for (String word : query.trim().split("\\s+")) {
			if (word.isBlank()) {
				continue;
			}
			if (word.startsWith("+") && word.length() > 1) {
				String norm = ToolDiscoverySupport.normalizeTerm(word.substring(1));
				if (!norm.isEmpty()) {
					required.add(norm);
				}
			}
			else if (word.startsWith("-") && word.length() > 1) {
				String norm = ToolDiscoverySupport.normalizeTerm(word.substring(1));
				if (!norm.isEmpty()) {
					excluded.add(norm);
				}
			}
			else {
				String norm = ToolDiscoverySupport.normalizeTerm(word);
				if (!norm.isEmpty()) {
					optional.add(norm);
				}
			}
		}
		return new QueryTerms(List.copyOf(required), List.copyOf(excluded), List.copyOf(optional));
	}

	/**
	 * 构建发现结果文本并动态装载（select:/fast-path 共用）。
	 * <p>
	 * 对发现的<b>未加载</b>（非 fixed）工具经 {@code ctx.callbacks().recordDynamicToolNames}
	 * 记录为动态工具，advisor 在下一轮合并进 tools 数组，LLM 直接调用。已加载（fixed）工具本就注入 tools
	 * 数组，直接提示调用即可，无需重复装载。
	 * </p>
	 * @param found 校验存在的工具名
	 * @param missing 不存在的工具名（可为空）
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载）
	 * @return 发现结果文本
	 */
	private ToolExecutionResult dynamicLoadResult(List<String> found, List<String> missing, ToolExecutionContext ctx) {
		StringBuilder sb = new StringBuilder();
		if (found.isEmpty()) {
			sb.append("未找到任何已注册的工具");
			if (!missing.isEmpty()) {
				sb.append("。以下工具不存在: ").append(String.join(", ", missing));
			}
			sb.append("。可先用 ")
				.append(HiddenToolsConstants.DEFERRED_TOOLS_PROMPT_TAG)
				.append(" 提示词中的工具名，或使用 ")
				.append(HiddenToolsConstants.SELECT_PREFIX)
				.append("<name> 精确选择。");
			return ToolExecutionResult.successText(sb.toString());
		}

		// 拆分已加载工具（fixed，已注入 tools 数组，直接调用）与未加载工具（deferred，需动态装载）
		List<String> fixed = found.stream().filter(name -> ctx.callbacks().isLoadedTool(name)).toList();
		List<String> deferred = found.stream().filter(name -> !ctx.callbacks().isLoadedTool(name)).toList();

		if (!fixed.isEmpty()) {
			sb.append("已找到 ").append(fixed.size()).append(" 个已加载工具: ").append(String.join(", ", fixed)).append("。");
			sb.append(" 这些工具已在工具列表中，请直接调用。");
		}
		if (!deferred.isEmpty()) {
			// 动态记录未加载工具，advisor 下一轮合并进 tools 数组。
			// 用 LinkedHashSet 保序（deferred 为 found 的先后顺序）：动态工具按此顺序追加到 tools 数组末尾，
			// 顺序稳定才能命中 KV 缓存——不能用 Set.copyOf（HashSet 会丢顺序）。
			ctx.callbacks().recordDynamicToolNames(new LinkedHashSet<>(deferred));
			if (!fixed.isEmpty()) {
				sb.append('\n');
			}
			sb.append("已找到 ")
				.append(deferred.size())
				.append(" 个工具，并已装载到工具列表: ")
				.append(String.join(", ", deferred))
				.append("。");
			sb.append("请直接调用这些工具。");
		}
		if (!missing.isEmpty()) {
			sb.append(" 以下工具不存在: ").append(String.join(", ", missing)).append("。");
		}
		return ToolExecutionResult.successText(sb.toString());
	}

	/** 打分候选工具（名称 + 描述 + 匹配分），供关键词搜索排序 */
	private record ScoredTool(String name, String description, double score) {
	}

	/**
	 * 高级操作符词组分：required（+ 前缀，AND 过滤）、excluded（- 前缀，NOT 过滤）、optional（无前缀，正常打分）。 各列表元素均为
	 * {@link ToolDiscoverySupport#normalizeTerm} 规范化后的小写词（空格分隔 token）。
	 */
	private record QueryTerms(List<String> required, List<String> excluded, List<String> optional) {
	}

}