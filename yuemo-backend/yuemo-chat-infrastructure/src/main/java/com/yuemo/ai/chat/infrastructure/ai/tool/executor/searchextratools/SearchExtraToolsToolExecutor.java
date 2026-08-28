package com.yuemo.ai.chat.infrastructure.ai.tool.executor.searchextratools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.constants.HiddenToolsConstants;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.searchextratools.SearchExtraToolsDecision;
import com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * SearchExtraTools 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link SearchExtraToolsDecision.SearchTools}（由
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.searchextratools.SearchExtraToolsToolPolicy}
 * 决策产生），执行工具发现，支持三种查询模式：
 * </p>
 * <ol>
 * <li>{@code select:name1,name2,...}（大小写不敏感）→ 精确选择并返回工具完整 schema（描述 + 输入参数结构），
 * 供 LLM 按参数正确构造 params</li>
 * <li>裸工具名（fast-path）→ 与允许集精确匹配单个工具，等同 {@code select:} 单名</li>
 * <li>其他查询串 → 关键词打分搜索（工具名 + 描述），返回 top-{@value #MAX_RESULTS}。支持高级操作符
 * {@code +required}（必须命中，AND 预过滤）与 {@code -excluded}（命中即排除），无前缀词正常打分</li>
 * </ol>
 *
 * <p>
 * <b>schema 按阶段下发</b>：发现/比较阶段（关键词搜索）只返回工具名 + 80 字截断描述（每个候选约 30 token，
 * 保持轻量）；确定阶段（{@code select:} 精确名）一步返回描述 + 完整 inputSchema——选定的下一步必然是
 * ExecuteExtraTool 调用、params 必须符合 schema，一步给全可消除「select 轻确认 → 猜参数 → 失败 → 再查
 * schema → 重试」的多轮失败环路。工具实际调用仍由 LLM 基于工具名调用 ExecuteExtraTool 中转完成。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅查注册中心工具名/描述集合（读操作），不做任何文件/网络 IO，不接触领域 ID（sessionId）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(SearchTools, ctx)"] --> B{"select: 前缀?"}
 *     B -- 是 --> C["精确选择: 逐个校验 + 返回完整 schema"]
 *     B -- 否 --> E{"裸工具名精确命中?"}
 *     E -- 是 --> F["fast-path: 单工具 schema"]
 *     E -- 否 --> G["关键词打分搜索（name + description）"]
 *     C --> I["返回发现结果文本"]
 *     F --> I
 *     G --> I
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class SearchExtraToolsToolExecutor implements ToolExecutor<SearchExtraToolsDecision> {

	/** 关键字搜索结果返回上限（对齐 claude-code max_results 默认值） */
	private static final int MAX_RESULTS = 5;

	/** 关键字搜索结果中工具描述的截断长度 */
	private static final int MAX_DESC_LENGTH = 80;

	/** 工具回调提供者（关键字搜索遍历内置 + MCP 全量工具，取 name + description 作语料） */
	private final ToolCallbackProvider toolCallbackProvider;

	/**
	 * {@link ToolCallbackProvider} 用 {@code @Lazy} 注入代理打断构造期循环依赖：
	 * {@code YuemoToolRegistryImpl} 构造时需要 {@code List<ToolExecutor>}（含本执行器），本执行器又依赖它作为
	 * {@code ToolCallbackProvider}（即 {@code YuemoToolRegistryImpl}）。延迟到 {@link #execute}
	 * 实际调用时才解析。
	 */
	public SearchExtraToolsToolExecutor(@Lazy ToolCallbackProvider toolCallbackProvider) {
		this.toolCallbackProvider = toolCallbackProvider;
	}

	@Override
	public ToolType supportType() {
		return ToolType.SEARCH_EXTRA_TOOLS;
	}

	@Override
	public ToolExecutionResult execute(SearchExtraToolsDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case SearchExtraToolsDecision.SearchTools d -> searchTools(d, ctx);
		};
	}

	/**
	 * 执行工具发现（三种查询模式）。
	 * @param d 发现决策（携带原始查询串）
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载）
	 * @return 发现结果文本（标记找到的工具 + 调用方式提示）
	 */
	private ToolExecutionResult searchTools(SearchExtraToolsDecision.SearchTools d, ToolExecutionContext ctx) {
		String rawQuery = d.rawQuery();
		String query = rawQuery == null ? "" : rawQuery.trim();

		// 0. 当前会话允许集内可发现的工具名（白名单工具全集，经 ctx.callbacks().resolveAllowedToolNames 从领域值对象
		// ToolWhitelist 取，与 isAllowedTool 门禁口径一致）。allowed 即 select:/fast-path 的校验范围，
		// 白名单外工具对本会话不可见、不可发现——避免受限子 Agent 经 SearchExtraTools 探测白名单外工具。
		Set<String> allowed = ctx.callbacks().resolveAllowedToolNames();

		// 1. select: 前缀（P2：大小写不敏感 + 前导 trim）→ 精确选择并返回完整 schema
		if (isSelectQuery(query)) {
			return selectTools(query, allowed, ctx);
		}

		// 2. 裸工具名精确匹配（fast-path）：LLM 从 <available-deferred-tools> 拿到确切名字后直接搜，
		// 等同 select: 单名（含 schema 下发）
		if (allowed.contains(query)) {
			log.info("[SEARCH_EXTRA_TOOLS] query={} fast-path 命中", query);
			return selectedResult(List.of(query), List.of(), ctx);
		}

		// 3. 关键词打分搜索
		return keywordSearch(query, ctx);
	}

	/**
	 * 判断查询串是否以 {@code select:} 前缀开头（P2：大小写不敏感，容忍 LLM 输出 {@code Select:}/{@code SELECT:}）。
	 */
	private static boolean isSelectQuery(String query) {
		return query.regionMatches(true, 0, HiddenToolsConstants.SELECT_PREFIX, 0,
				HiddenToolsConstants.SELECT_PREFIX.length());
	}

	/**
	 * 精确选择并返回完整 schema：解析 {@code select:name1,name2,...}，逐个校验工具名存在（P2：名字 trim +
	 * 忽略空白项），对存在的工具从 {@link ToolCallbackProvider#getTools} 取回调，拼出「描述 + 完整 inputSchema」文本
	 * （数据来自 {@code ToolDefinition#inputSchema()}）。
	 * <p>
	 * 选定的下一步必然是 ExecuteExtraTool 调用、params 必须符合 schema，因此选定即一步下发完整参数结构， 让 LLM
	 * 拿到准确的参数结构后再构造 params，降低参数猜错率（消除「轻确认 → 猜参数 → 失败重试」环路）。
	 * </p>
	 * @param query 完整查询串（已确认 select: 前缀）
	 * @param all 当前会话允许集内可发现的工具名（白名单工具全集，由调用方经 {@code resolveAllowedToolNames}
	 * 取得，白名单外视为不存在）
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载）
	 * @return 发现结果文本（工具描述 + 完整 schema + 调用方式提示）
	 */
	private ToolExecutionResult selectTools(String query, Set<String> all, ToolExecutionContext ctx) {
		String body = query.substring(HiddenToolsConstants.SELECT_PREFIX.length()).trim();
		List<String> found = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		for (String name : parseNameList(body)) {
			if (all.contains(name)) {
				found.add(name);
			}
			else {
				missing.add(name);
			}
		}
		log.info("[SEARCH_EXTRA_TOOLS] select: query={} found={} missing={}", query, found, missing);
		return selectedResult(found, missing, ctx);
	}

	/**
	 * 解析逗号分隔的工具名列表（P2：trim + 忽略空白项）。
	 * @param body 前缀后剩余内容（可为空）
	 * @return 去空白后的工具名列表（可能为空）
	 */
	private static List<String> parseNameList(String body) {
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
	 * 关键词打分搜索：对 query 分词（英文 CamelCase/分隔符拆分，中文整句保留），对全量工具（内置 + MCP）的名称 （CamelCase
	 * 拆分小写）与描述做子串命中打分，返回 top-{@value #MAX_RESULTS}。
	 * <p>
	 * 支持高级查询操作符（对齐 claude-code SearchExtraTools，并增强 {@code -} 排除）：
	 * </p>
	 * <ul>
	 * <li>{@code +term}：required，候选工具必须全部命中（AND 预过滤），如 {@code "+slack send"} 要求名字/描述含
	 * slack</li>
	 * <li>{@code -term}：excluded，命中即被过滤掉（NOT），如 {@code "+read -write"} 排除含 write 的工具</li>
	 * <li>无前缀词：optional，正常参与打分排序</li>
	 * </ul>
	 * <p>
	 * ponytail: 不引入搜索依赖，简单子串打分即可覆盖大部分发现需求；若后续要语义搜索再引入索引/向量检索。 打分权重：名称整句命中 +5、名称 token 命中
	 * +2、描述整句命中 +3（覆盖中文 query）、描述 token 命中 +1。 操作符模式下打分词 = required + optional（各词先
	 * CamelCase 分词规范化），required/excluded 仅做命中过滤。
	 * </p>
	 * @param query 非 select:、非裸工具名的查询串
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载）
	 * @return 发现结果文本（匹配工具名 + 简短描述 + 调用方式提示）
	 */
	private ToolExecutionResult keywordSearch(String query, ToolExecutionContext ctx) {
		QueryTerms terms = parseQueryTerms(query);
		boolean hasOperators = !terms.required().isEmpty() || !terms.excluded().isEmpty();

		Set<String> allNames = ctx.callbacks().resolveAllowedToolNames();
		List<ToolCallback> allCallbacks = toolCallbackProvider.getTools(allNames);

		String queryLower = query.toLowerCase(Locale.ROOT);
		List<String> queryTokens = tokenize(query);
		// 操作符模式：打分词 = required + optional（去重保序）；纯可选场景用原始分词
		List<String> scoringTerms = hasOperators ? concatDistinct(terms.required(), terms.optional()) : List.of();

		List<ScoredTool> scored = new ArrayList<>();
		for (ToolCallback cb : allCallbacks) {
			String name = cb.getToolDefinition().name();
			// 已加载工具已注入 tools 数组，LLM 可直接调用，无需经 SearchExtraTools 发现（对齐 claude-code 只搜
			// deferred；判定经 ctx.callbacks().isLoadedTool 回调编排层，与 tools 数组注入口径一致）
			if (ctx.callbacks().isLoadedTool(name)) {
				continue;
			}
			String desc = cb.getToolDefinition().description() == null ? "" : cb.getToolDefinition().description();
			String nameText = String.join(" ", tokenize(name));
			String descLower = desc.toLowerCase(Locale.ROOT);

			// 操作符过滤：excluded 命中即排除；required 需全部命中（AND）
			if (hasOperators) {
				if (terms.excluded().stream().anyMatch(t -> matchesTool(nameText, descLower, t))) {
					continue;
				}
				if (!terms.required().stream().allMatch(t -> matchesTool(nameText, descLower, t))) {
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
				score += 5; // 查询串整体命中工具名（如 "slack" → "mcp slack send message"）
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
				score += 3; // 查询串整体命中描述（覆盖中文 query 场景）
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
			log.info("[SEARCH_EXTRA_TOOLS] query={} 无匹配", query);
			return ToolExecutionResult.successText(msg);
		}

		scored.sort(Comparator.comparing(ScoredTool::score).reversed().thenComparing(ScoredTool::name));
		List<ScoredTool> top = scored.stream().limit(MAX_RESULTS).toList();
		log.info("[SEARCH_EXTRA_TOOLS] keyword query={} matched={}", query,
				top.stream().map(ScoredTool::name).toList());

		// 关键字搜索附带简短描述，帮助 LLM 从多个候选中挑出合适工具（不触发完整 schema 下发）
		StringBuilder sb = new StringBuilder();
		sb.append("已找到 ").append(top.size()).append(" 个匹配工具:\n");
		for (ScoredTool st : top) {
			sb.append("- ").append(st.name());
			String brief = abbreviate(st.description());
			if (!brief.isEmpty()) {
				sb.append(": ").append(brief);
			}
			sb.append('\n');
		}
		sb.append(String.format("确定目标后先用 %s<name> 获取完整参数结构，再使用 %s 调用，参数格式: {\"%s\": \"<name>\", \"%s\": {...}}。",
				HiddenToolsConstants.SELECT_PREFIX, ToolType.EXECUTE_EXTRA_TOOL.toolName(),
				HiddenToolsConstants.PARAM_TOOL_NAME, HiddenToolsConstants.PARAM_PARAMS));
		return ToolExecutionResult.successText(sb.toString());
	}

	/**
	 * 解析查询串为操作符词组分（P1 高级操作符）。
	 * <p>
	 * 按空白切分词后：{@code +} 前缀（长度>1）进 required、{@code -} 前缀（长度>1）进 excluded、其余进 optional。
	 * 每个词先经 {@link #normalizeTerm} 规范化为空格分隔的小写 token（如 {@code +SendMessage} →
	 * {@code send message}）， 规范化后为空的词 （纯中文/标点）被忽略。
	 * </p>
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
				String norm = normalizeTerm(word.substring(1));
				if (!norm.isEmpty()) {
					required.add(norm);
				}
			}
			else if (word.startsWith("-") && word.length() > 1) {
				String norm = normalizeTerm(word.substring(1));
				if (!norm.isEmpty()) {
					excluded.add(norm);
				}
			}
			else {
				String norm = normalizeTerm(word);
				if (!norm.isEmpty()) {
					optional.add(norm);
				}
			}
		}
		return new QueryTerms(List.copyOf(required), List.copyOf(excluded), List.copyOf(optional));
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
	private static String normalizeTerm(String word) {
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
	private static boolean matchesTool(String nameText, String descLower, String term) {
		return nameText.contains(term) || descLower.contains(term);
	}

	/**
	 * 合并两个词列表（去重保序），供操作符模式构造打分词 = required + optional。
	 * @param first 首个列表
	 * @param second 追加列表
	 * @return 去重保序合并结果
	 */
	private static List<String> concatDistinct(List<String> first, List<String> second) {
		Set<String> merged = new LinkedHashSet<>(first);
		merged.addAll(second);
		return new ArrayList<>(merged);
	}

	/**
	 * 构建「未找到」提示文本（select:/fast-path 未命中任何已注册工具时）。
	 * @param missing 不存在的工具名（可为空）
	 * @return 未找到提示文本（引导回 deferred 列表或 select: 精确选择）
	 */
	private ToolExecutionResult notFoundResult(List<String> missing) {
		StringBuilder sb = new StringBuilder("未找到任何已注册的工具");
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

	/**
	 * 构建选定结果文本（工具描述 + 完整 inputSchema + 调用方式提示）。
	 * <p>
	 * 已加载工具的 schema 已随 tools 数组固定注入，无需重复下发，提示直接调用；仅对未加载工具（deferred） 下发完整 schema，供 LLM
	 * 在调用前拿到准确的参数结构。判定经 {@code ctx.callbacks().isLoadedTool} 回调 编排层，与 tools 数组注入口径完全一致。
	 * </p>
	 * @param found 校验存在的工具名
	 * @param missing 不存在的工具名（可为空）
	 * @param ctx 执行上下文（提供 callbacks 回调编排层判断工具是否已加载）
	 * @return 选定结果文本；found 为空时复用 {@link #notFoundResult} 的「未找到」提示
	 */
	private ToolExecutionResult selectedResult(List<String> found, List<String> missing, ToolExecutionContext ctx) {
		if (found.isEmpty()) {
			return notFoundResult(missing);
		}

		// 拆分已加载工具（fixed，schema 已在 tools 数组，无需下发）与未加载工具（deferred，需下发 schema）
		List<String> fixed = found.stream().filter(name -> ctx.callbacks().isLoadedTool(name)).toList();
		List<String> deferred = found.stream().filter(name -> !ctx.callbacks().isLoadedTool(name)).toList();

		StringBuilder sb = new StringBuilder();
		if (!fixed.isEmpty()) {
			sb.append("已加载工具可直接调用，无需查询参数结构: ").append(String.join(", ", fixed)).append("。\n");
		}

		if (!deferred.isEmpty()) {
			// 批量取回调并按名字索引（getTools 可能静默跳过未注册名，故对缺失回调做容错）
			Map<String, ToolCallback> byName = new HashMap<>();
			for (ToolCallback cb : toolCallbackProvider.getTools(Set.copyOf(deferred))) {
				byName.put(cb.getToolDefinition().name(), cb);
			}

			sb.append("已找到 ").append(deferred.size()).append(" 个工具的完整信息:\n");
			for (String name : deferred) {
				sb.append("--- ").append(name).append(" ---\n");
				appendToolDetail(sb, byName.get(name));
			}
			if (!missing.isEmpty()) {
				sb.append("以下工具不存在: ").append(String.join(", ", missing)).append("。\n");
			}
			sb.append(String.format("请使用 %s 调用该工具，参数格式: {\"%s\": \"<name>\", \"%s\": {...}}。",
					ToolType.EXECUTE_EXTRA_TOOL.toolName(), HiddenToolsConstants.PARAM_TOOL_NAME,
					HiddenToolsConstants.PARAM_PARAMS));
		}
		else if (!missing.isEmpty()) {
			sb.append("以下工具不存在: ").append(String.join(", ", missing)).append("。\n");
		}
		return ToolExecutionResult.successText(sb.toString());
	}

	/**
	 * 追加单个工具的描述与完整 schema 到结果文本。
	 * @param sb 结果文本缓冲
	 * @param cb 目标工具回调（可能为 null，若回调源缺失）
	 */
	private static void appendToolDetail(StringBuilder sb, ToolCallback cb) {
		if (cb == null) {
			sb.append("(无法获取该工具详情)\n");
			return;
		}
		String desc = cb.getToolDefinition().description();
		if (desc != null && !desc.isBlank()) {
			sb.append("描述: ").append(desc.replace('\n', ' ').replace('\r', ' ').trim()).append('\n');
		}
		String schema = cb.getToolDefinition().inputSchema();
		if (schema != null && !schema.isBlank()) {
			sb.append("输入参数 Schema:\n").append(schema).append('\n');
		}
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
	private static List<String> tokenize(String text) {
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
	 * 描述截断为单行摘要（换行替换为空格，超过 {@link #MAX_DESC_LENGTH} 截断）。
	 * @param desc 原始描述
	 * @return 截断后的单行摘要（可能为空）
	 */
	private static String abbreviate(String desc) {
		String oneLine = desc.replace('\n', ' ').replace('\r', ' ').trim();
		if (oneLine.length() <= MAX_DESC_LENGTH) {
			return oneLine;
		}
		return oneLine.substring(0, MAX_DESC_LENGTH) + "…";
	}

	/** 打分候选工具（名称 + 描述 + 匹配分），供关键词搜索排序 */
	private record ScoredTool(String name, String description, double score) {
	}

	/**
	 * 高级操作符词组分：required（+ 前缀，AND 过滤）、excluded（- 前缀，NOT 过滤）、optional（无前缀，正常打分）。 各列表元素均为
	 * {@link #normalizeTerm} 规范化后的小写词（空格分隔 token）。
	 */
	private record QueryTerms(List<String> required, List<String> excluded, List<String> optional) {
	}

}
