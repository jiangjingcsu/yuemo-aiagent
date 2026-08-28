package com.yuemo.ai.chat.infrastructure.ai.tool.executor.websearch;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.enums.WebSearchProviderChoice;
import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.model.capability.tool.websearch.WebSearchDecision;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WebSearchOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.SearchResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.WebSearchProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.WebSearchProviderHealth;

import lombok.extern.slf4j.Slf4j;

/**
 * WebSearch 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link WebSearchDecision}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.websearch.WebSearchToolPolicy}
 * 决策产生），通过 {@code switch} 穷尽匹配 {@link WebSearchDecision.SearchWeb} 子类型， 按降级链路执行网络搜索（用户选定 provider → Mega 兜底）。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（HTTP 调用 provider、解析响应、拼接 LLM 文本），不含任何领域决策逻辑
 * （query 非空、count 范围、freshness 格式校验已在 domain 层完成）。
 * </p>
 *
 * <p>
 * <b>降级链路</b>（用户选定 provider → Mega 兜底）：
 * <ol>
 * <li>读 {@link ToolConfigPort.Web.Search#provider()} 取用户选定 provider（SearXNG/Bocha/AnySearch）</li>
 * <li>读 {@link WebSearchProviderHealth} 缓存判断该 provider 可用性，可用则调用，失败或不可用则降级</li>
 * <li>调 Mega（多引擎聚合，无外部依赖，永远可用），失败则降级链路全失败抛错</li>
 * </ol>
 * 探针周期内的实时故障由调用方 try-catch 兜底（探针缓存只是优化路径，不保证实时性）。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(SearchWeb, ctx)"] --> B["count 兜底(0→defaultCount)"]
 *     B --> C["降级链路搜索 fallbackChain(choice)"]
 *     C --> D{"结果非空?"}
 *     D -- 是 --> E["拼接 LLM 文本"]
 *     D -- 否 --> F["返回:未找到搜索结果"]
 *     E --> G["返回 ToolExecutionResult(text, WebSearchOutput)"]
 *
 *     subgraph fallbackChain ["降级链路 fallbackChain"]
 *         C1["choice → selectedType<br/>health.isAvailable(selectedType)?"] -- 是 --> C2["调用户选定 provider"]
 *         C1 -- 否/失败 --> C3["调 MegaSearchProvider（兜底）"]
 *         C2 -- 成功 --> C4["返回(selectedType)"]
 *         C2 -- 失败 --> C3
 *         C3 -- 成功 --> C5["返回(MEGA)"]
 *         C3 -- 失败 --> C6["抛异常:降级链路全失败"]
 *     end
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class WebSearchToolExecutor implements ToolExecutor<WebSearchDecision> {

	/** 按 provider 类型索引的 provider 表（Spring 自动收集所有 WebSearchProvider Bean） */
	private final Map<WebSearchProviderType, WebSearchProvider> providers;

	private final WebSearchProviderHealth health;

	/**
	 * 构造 WebSearchToolExecutor。
	 * @param providers 所有已注册的 {@link WebSearchProvider} Bean（Spring 自动收集，按
	 * {@link WebSearchProvider#name()} 索引）
	 * @param health provider 健康探针 + 可用性缓存（SearXNG / Bocha）
	 */
	public WebSearchToolExecutor(List<WebSearchProvider> providers, WebSearchProviderHealth health) {
		this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(WebSearchProvider::name, p -> p));
		this.health = health;
	}

	@Override
	public ToolType supportType() {
		return ToolType.WEB_SEARCH;
	}

	/**
	 * 执行网络搜索决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link WebSearchDecision} 的 sealed 子类型，编译期保证覆盖所有情况。 Decision
	 * 自携带 {@code query}/{@code count}/{@code freshness}，执行器无需回溯 {@code ToolCallRequest}。
	 * </p>
	 * @param decision 领域决策（携带 query/count/freshness）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(WebSearchDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case WebSearchDecision.SearchWeb s -> searchWeb(s, ctx);
		};
	}

	/**
	 * 按降级链路执行网络搜索（用户选定 provider → Mega 兜底）。
	 * @param d 搜索决策（携带 query/count/freshness）
	 * @param ctx 执行上下文
	 * @return 执行结果（成功路径附带 WebSearchOutput 结构化数据，错误兜底仅文本）
	 */
	private ToolExecutionResult searchWeb(WebSearchDecision.SearchWeb d, ToolExecutionContext ctx) {
		ToolConfigPort.Web.Search searchCfg = ctx.toolConfigPort().web().search();
		// count 兜底：决策阶段 count=null 时透传 0，此处用配置 defaultCount 覆盖；有值时取 >=1
		int count = d.count() > 0 ? d.count() : searchCfg.defaultCount();
		log.info("[WEB_SEARCH] query={} count={} provider={}", d.query(), count, searchCfg.provider().code());

		// ponytail: freshness 当前 provider 接口不支持，保留供未来升级；如需启用需扩展 WebSearchProvider.search
		// 签名
		FallbackResult result;
		try {
			result = fallbackChain(d.query(), count, searchCfg.provider());
		}
		catch (WebSearchException e) {
			log.error("[WEB_SEARCH] 降级链路全部失败 query={}", d.query(), e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED,
					"降级链路全部失败（" + searchCfg.provider().code() + "/Mega）: " + e.getMessage());
		}

		// 空结果是搜索完成（SUCCESS），结果是「未匹配」
		if (result.results().isEmpty()) {
			return ToolExecutionResult.successText("未找到与「" + d.query() + "」相关的搜索结果。建议尝试不同的关键词。");
		}

		return ToolExecutionResult.success(new WebSearchOutput(d.query(), result.providerType(), result.results()),
				List.of(new ToolTextContent(formatResults(d.query(), result.providerType(), result.results()))));
	}

	/**
	 * 降级链路：用户选定 provider → Mega 兜底。
	 * <p>
	 * 先将 {@link WebSearchProviderChoice} 映射到 {@link WebSearchProviderType}， 调
	 * {@link #tryProvider} 尝试用户选定 provider（探针缓存可用才尝试）； 失败或不可用时降级到 Mega 兜底（不查探针缓存，永远尝试）。
	 * 两层均失败时抛 {@link WebSearchException} 由调用方处理。
	 * </p>
	 * <p>
	 * ponytail: 用户选定 provider 抛任意 Exception 时，{@link #tryProvider} 的 catch 块统一捕获并返回
	 * null，触发降级 Mega——本方法只保证降级链路通畅。
	 * </p>
	 * @param query 搜索查询词
	 * @param count 期望返回结果数
	 * @param choice 用户选定的 provider（来自 {@link ToolConfigPort.Web.Search#provider()}）
	 * @return 搜索结果 + 实际使用的 provider 类型（始终非 null，可能 results 为空）
	 * @throws WebSearchException 用户选定 provider 与 Mega 均失败时抛出
	 */
	private FallbackResult fallbackChain(String query, int count, WebSearchProviderChoice choice) {
		List<String> errors = new ArrayList<>(2);

		// 第一层：用户选定 provider（SEARXNG/BOCHA/ANYSEARCH → WebSearchProviderType）
		WebSearchProviderType selectedType = toProviderType(choice);
		FallbackResult result = tryProvider(selectedType, query, count, errors, "降级到 Mega");
		if (result != null) {
			return result;
		}

		// 第二层：Mega（兜底，永远尝试，不查探针缓存）
		WebSearchProvider mega = providers.get(WebSearchProviderType.MEGA);
		if (mega == null) {
			throw new WebSearchException("降级链路全部失败：Mega provider 未注册，已注册: "
					+ providers.keySet().stream().map(WebSearchProviderType::code).toList());
		}
		try {
			return new FallbackResult(WebSearchProviderType.MEGA, mega.search(query, count));
		}
		catch (Exception e) {
			log.error("[WEB_SEARCH] Mega 兜底失败，降级链路全部失败 query={}", query, e);
			errors.add(WebSearchProviderType.MEGA.code() + ": " + e.getMessage());
			throw new WebSearchException("降级链路全部失败（" + choice.code() + "/Mega）: " + errors);
		}
	}

	/**
	 * 用户可选 provider 枚举到 provider 身份标识的映射。
	 * <p>
	 * ponytail: 三个枚举值一一对应同名 {@link WebSearchProviderType}，MEGA 不在用户可选范围故不在此映射。 如未来新增用户可选
	 * provider，需同步扩展此处与两个枚举。
	 * </p>
	 * @param choice 用户选定的 provider
	 * @return 对应的 provider 身份标识（用于 providers 索引与探针查询）
	 */
	private WebSearchProviderType toProviderType(WebSearchProviderChoice choice) {
		return switch (choice) {
			case SEARXNG -> WebSearchProviderType.SEARXNG;
			case BOCHA -> WebSearchProviderType.BOCHA;
			case ANYSEARCH -> WebSearchProviderType.ANYSEARCH;
		};
	}

	/**
	 * 尝试调用单个 provider（探针缓存可用 + provider 已注册才尝试）。
	 * <p>
	 * ponytail: 提取此方法消除用户选定 provider 层的 try-catch+降级日志+错误收集样板代码。 用户选定层走此逻辑， Mega
	 * 兜底层因不查探针缓存而单独处理。
	 * </p>
	 * @param type provider 类型（用户选定 provider：SEARXNG/BOCHA/ANYSEARCH）
	 * @param query 搜索查询词
	 * @param count 期望返回结果数
	 * @param errors 错误收集列表（失败时追加 "type: message"）
	 * @param degradeMsg 降级日志描述（如 "降级到 Mega"）
	 * @return 成功时返回 FallbackResult；未尝试或失败时返回 null
	 */
	private FallbackResult tryProvider(WebSearchProviderType type, String query, int count, List<String> errors,
			String degradeMsg) {
		WebSearchProvider provider = providers.get(type);
		if (provider == null || !health.isAvailable(type)) {
			return null;
		}
		try {
			return new FallbackResult(type, provider.search(query, count));
		}
		catch (Exception e) {
			log.warn("[WEB_SEARCH] {} 调用失败，{}: {}", type.code(), degradeMsg, e.getMessage());
			errors.add(type.code() + ": " + e.getMessage());
			return null;
		}
	}

	/**
	 * 将搜索结果拼接为 LLM 友好的文本。
	 * <p>
	 * 格式：每条结果含序号、标题、URL、片段，有详细内容（summary）的额外追加。
	 * </p>
	 * @param query 原始查询词
	 * @param providerType 实际使用的 provider 类型
	 * @param results 搜索结果列表
	 * @return LLM 可读的文本
	 */
	private String formatResults(String query, WebSearchProviderType providerType, List<SearchResult> results) {
		StringBuilder sb = new StringBuilder(results.size() * 256);
		sb.append("搜索「")
			.append(query)
			.append("」找到 ")
			.append(results.size())
			.append(" 条结果（provider: ")
			.append(providerType.code())
			.append("）：\n\n");
		for (int i = 0; i < results.size(); i++) {
			SearchResult r = results.get(i);
			sb.append("## ").append(i + 1).append(". ").append(r.title()).append("\n");
			sb.append("URL: ").append(r.url()).append("\n");
			if (r.snippet() != null && !r.snippet().isBlank()) {
				sb.append("摘要: ").append(r.snippet()).append("\n");
			}
			if (r.content() != null && !r.content().isBlank()) {
				sb.append("详细内容: ").append(r.content()).append("\n");
			}
			sb.append("\n");
		}
		return sb.toString();
	}

	/**
	 * 降级链路单层调用结果。
	 *
	 * @param providerType 实际使用的 provider 类型
	 * @param results 搜索结果列表（可能为空，不应为 null）
	 */
	private record FallbackResult(WebSearchProviderType providerType, List<SearchResult> results) {
	}

	/** 降级链路全部失败时抛出（message 中携带各层错误摘要） */
	private static class WebSearchException extends RuntimeException {

		@Serial
		private static final long serialVersionUID = 1L;

		WebSearchException(String message) {
			super(message);
		}

	}

}
