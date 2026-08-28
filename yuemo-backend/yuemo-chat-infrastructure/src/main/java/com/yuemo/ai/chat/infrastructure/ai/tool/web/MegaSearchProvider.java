package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.io.Serial;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import lombok.extern.slf4j.Slf4j;

/**
 * 多引擎聚合搜索 provider（参考 OpenSerp {@code /mega/search} 思想）。
 * <p>
 * 并发调用多个 {@link SearchEngine}（百度/必应/搜狗/360 等 SERP 引擎）,按归一化 URL 去重, 用
 * {@code score=sum(1/rank)/engines_queried} 聚类排序,允许部分引擎失败。 全部引擎失败才报错,否则用成功的引擎结果聚合。
 * </p>
 *
 * <p>
 * <b>配置驱动</b>: 引擎实例不再通过 Spring DI 注入 {@code List<SearchEngine>},而是由本类消费
 * {@link ToolConfigPort.Web.Search#serpEngines()} 配置列表, 按需构建 {@link SerpSearchEngine} 实例并按
 * {@code engine.name()} 缓存({@link #engineCache})。 配置 PATCH 变更时复用旧实例(与原
 * {@code AbstractSearchEngine} 构造时固化 {@code OkHttpClient} 的行为一致), 避免每次 search 重建 client 的开销。
 * </p>
 *
 * <p>
 * <b>聚类算法</b>（复刻 OpenSerp {@code core/clusters.go}）：
 * <ul>
 * <li>按归一化 URL（scheme + 小写 host + path，去 trailing slash，删跟踪参数，保留有效 query）去重</li>
 * <li>同一 URL 在多个引擎出现时，score = sum(1/rank) / engines_queried，封顶 1.0（rank<=0 按 1 兜底）</li>
 * <li>按 score 降序、bestRank 升序排序</li>
 * <li>从每个 cluster 取最佳 occurrence 的 SearchResult，重新分配 1..N rank</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>失败容忍</b>：每个引擎独立调用，任一失败只记录到 {@code enginesFailed} 列表， 不中断其他引擎。全部失败才抛异常。
 * </p>
 *
 * <p>
 * <b>整体超时</b>：聚合层用 {@link ExecutorService#invokeAll(tasks, timeout, unit)} 一次性等待所有引擎，
 * 超时后未完成的 future 自动 {@code cancel(true)}，避免逐引擎串行 get 导致总耗时放大到 N×T。
 * </p>
 *
 * <p>
 * 工具执行流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count)"] --> B["解析 mega.engines 配置筛选启用的引擎"]
 *     B --> C["invokeAll 并发提交各引擎任务（虚拟线程 + 整体超时）"]
 *     C --> D["invokeAll 超时自动 cancel 未完成任务"]
 *     D --> E{"全部失败?"}
 *     E -- 是 --> F["抛异常：所有引擎均失败"]
 *     E -- 否 --> G["收集成功引擎的结果，记录失败引擎"]
 *     G --> H["归一化 URL 去重 + 聚类 score 计算"]
 *     H --> I["按 score 降序、bestRank 升序排序"]
 *     I --> J["取每 cluster 最佳结果，重排 1..N rank"]
 *     J --> K["按 count 截断"]
 *     K --> L["返回 List<SearchResult>"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class MegaSearchProvider implements WebSearchProvider {

	/**
	 * 聚合器层面等待各引擎的总超时兜底默认值（秒），防止某个引擎卡死拖垮聚合。
	 * <p>
	 * 运行时实际生效值从 {@link #configPort} 的
	 * {@link ToolConfigPort.Web.Search.Mega#aggregateTimeoutSeconds()} 读取。
	 * {@link BusinessConfigHolder} 已通过字段级合并保证该字段非 null（缺省从 yml 兜底）， 业务代码无需再做 null 判断。
	 * </p>
	 * <p>
	 * ponytail: 该常量仅在 yml 未配置且 PATCH 未传该字段时由 {@link #resolveAggregateTimeoutSeconds}
	 * 兜底使用——理论上 {@link BusinessConfigHolder} 已保证非 null，本常量为防御性双保险，可后续移除。
	 * </p>
	 */
	private static final long AGGREGATE_TIMEOUT_SECONDS = 30;

	/**
	 * 业务配置端口（每次 search 实时读取 mega 配置与 serpEngines，支持运行时 PATCH 热更新）。
	 * <p>
	 * 注入 {@link ToolConfigPort}（由 {@code BusinessConfigHolder} 实现）， 通过
	 * {@code port.web().search().mega()}/{@code port.web().search().serpEngines()}
	 * 取当前生效值。
	 * </p>
	 */
	private final ToolConfigPort configPort;

	/**
	 * 引擎实例缓存(按 {@link SerpEngineConfig#name()} 索引)。
	 * <p>
	 * ponytail: 缓存 {@link SerpSearchEngine} 实例(含 {@code OkHttpClient}), 避免每次 search 重建
	 * client 的开销。 配置 PATCH 变更时复用旧实例——与原 {@code AbstractSearchEngine} 构造时固化 client 的行为一致,
	 * 如需真正热更新 client,可后续引入 tools 段配置变更事件清空本缓存。
	 * </p>
	 * <p>
	 * 线程安全: 用 {@link ConcurrentHashMap} 支持虚拟线程并发 search 时 {@code computeIfAbsent} 安全构建。
	 * 构建逻辑在外层先判 cfg 存在性，mapping function 内一定返回非 null 实例， 避免
	 * {@code ConcurrentHashMap.computeIfAbsent} 不允许 null value 的限制。
	 * </p>
	 */
	private final Map<String, SearchEngine> engineCache = new ConcurrentHashMap<>();

	/**
	 * 构造 MegaSearchProvider。
	 * @param configPort 工具配置端口（由 BusinessConfigHolder 实现，运行时读取 mega 段与 serpEngines 生效值）
	 */
	public MegaSearchProvider(ToolConfigPort configPort) {
		this.configPort = configPort;
	}

	@Override
	public WebSearchProviderType name() {
		return WebSearchProviderType.MEGA;
	}

	/**
	 * 解析当前生效的聚合总超时（每次 search 实时读取，支持运行时 PATCH 热更新）。
	 * <p>
	 * 从 {@link #configPort} 的 {@link ToolConfigPort.Web.Search.Mega} 子段读取
	 * {@code aggregateTimeoutSeconds}；字段为 0/负值时回退到 {@link #AGGREGATE_TIMEOUT_SECONDS}（30
	 * 秒）。
	 * </p>
	 * <p>
	 * {@link BusinessConfigHolder} 已通过字段级合并保证该字段非 null，故无需 null 判断；
	 * 0/负值兜底保留作为运行时合法性校验（防止用户 PATCH 一个非法值）。
	 * </p>
	 * @param megaCfg mega 配置子段（已从 configPort 读取，由配置层保证非 null）
	 * @return 当前生效的聚合总超时（秒）
	 */
	protected long resolveAggregateTimeoutSeconds(ToolConfigPort.Web.Search.Mega megaCfg) {
		long configured = megaCfg.aggregateTimeoutSeconds();
		return configured > 0 ? configured : AGGREGATE_TIMEOUT_SECONDS;
	}

	@Override
	public List<SearchResult> search(String query, int count) throws Exception {
		// 每次 search 实时读取生效值（支持运行时 PATCH 热更新）
		ToolConfigPort.Web.Search.Mega megaCfg = configPort.web().search().mega();
		ResolvedEngines resolved = resolveActiveEngines(megaCfg);
		if (resolved.active().isEmpty()) {
			// 复用 resolveActiveEngines 已构造的 configuredNames，避免再次遍历 serpEngines
			throw new IllegalStateException("mega.engines 配置无效：未匹配到任何已配置引擎。已配置: " + resolved.configuredNames()
					+ "，mega.engines: " + megaCfg.engines());
		}
		List<SearchEngine> activeEngines = resolved.active();

		int perEngineCount = Math.max(count, megaCfg.perEngineCount());
		long aggregateTimeoutSeconds = resolveAggregateTimeoutSeconds(megaCfg);
		List<EngineResult> engineResults = searchConcurrently(query, perEngineCount, activeEngines,
				aggregateTimeoutSeconds);

		// 区分「调用成功」（含空结果）和「调用失败」，用 error==null 判断成功
		// er.results 在成功路径下必非 null（AbstractSearchEngine.search 不会返回 null），无需 null 检查
		List<SearchResult> successResults = new ArrayList<>();
		List<String> failedEngines = new ArrayList<>();
		List<String> succeededEngines = new ArrayList<>();
		for (EngineResult er : engineResults) {
			if (er.error != null) {
				failedEngines.add(er.engineName);
				log.warn("[MEGA] 引擎 {} 失败: {}", er.engineName, er.error.getMessage());
			}
			else {
				succeededEngines.add(er.engineName);
				successResults.addAll(er.results);
			}
		}

		// 全部引擎调用失败才报错（与 OpenSerp ErrAllEnginesFailed 一致）
		if (succeededEngines.isEmpty()) {
			throw new MegaSearchException("所有引擎均失败: " + failedEngines);
		}
		if (!failedEngines.isEmpty()) {
			log.info("[MEGA] 搜索「{}」部分引擎失败: {}，成功引擎: {}", query, failedEngines, succeededEngines);
		}
		// 有引擎成功但全部空结果，返回空列表
		if (successResults.isEmpty()) {
			log.info("[MEGA] 搜索「{}」所有成功引擎均返回空结果，成功引擎: {}", query, succeededEngines);
			return List.of();
		}

		List<SearchResult> aggregated = aggregateAndRank(successResults, activeEngines.size());
		if (aggregated.size() > count) {
			// List.copyOf 返回不可变快照，避免 subList 视图回写原 list 的隐患
			aggregated = List.copyOf(aggregated.subList(0, count));
		}
		return aggregated;
	}

	/**
	 * 解析 {@code mega.engines} 配置,筛选启用的引擎并按需构建/缓存实例。
	 * <p>
	 * 配置格式为逗号分隔的引擎名(如 {@code baidu,bing,sogou,so360})。 引擎实例从 {@link #engineCache} 按
	 * {@code engine.name()} 复用,缓存未命中时从 {@link ToolConfigPort.Web.Search#serpEngines()}
	 * 查找匹配的 {@link SerpEngineConfig} 并构建 {@link SerpSearchEngine} 实例。
	 * 跳过未注册或未配置的引擎名(配置漂移容错)。
	 * </p>
	 * <p>
	 * 返回 {@link ResolvedEngines} 同时携带 {@code configuredNames}, 供调用方异常路径复用,避免再次遍历
	 * {@code serpEngines()}。
	 * </p>
	 */
	private ResolvedEngines resolveActiveEngines(ToolConfigPort.Web.Search.Mega megaCfg) {
		// 当前生效的 SERP 引擎配置列表(按 name 索引,便于按配置名查找 SerpEngineConfig)
		// 用 LinkedHashMap 保留 yml 中的配置顺序，便于日志可读
		Map<String, SerpEngineConfig> configByName = configPort.web()
			.search()
			.serpEngines()
			.stream()
			.collect(Collectors.toMap(SerpEngineConfig::name, c -> c, (a, b) -> a, LinkedHashMap::new));

		Set<String> requested = Arrays.stream(megaCfg.engines().split(","))
			.map(String::strip)
			.filter(s -> !s.isEmpty())
			.collect(Collectors.toCollection(LinkedHashSet::new));

		List<SearchEngine> active = new ArrayList<>(requested.size());
		for (String name : requested) {
			SerpEngineConfig cfg = configByName.get(name);
			if (cfg == null) {
				log.warn("[MEGA] 配置的引擎 '{}' 未注册，跳过（serp-engines 已配置: {}）", name, configByName.keySet());
				continue;
			}
			// computeIfAbsent: 并发首次 search 时只会有一个线程构建 SerpSearchEngine（含 OkHttpClient）
			// cfg 已在外层判空，mapping function 一定返回非 null 实例，符合 ConcurrentHashMap 限制
			active.add(engineCache.computeIfAbsent(name, k -> new SerpSearchEngine(configPort, cfg)));
		}
		return new ResolvedEngines(active, configByName.keySet());
	}

	/**
	 * 并发调用所有引擎，用虚拟线程池 + {@code invokeAll(timeout)} 实现整体超时。
	 * <p>
	 * 每个引擎一个 {@link Callable} task，用
	 * {@link ExecutorService#invokeAll(tasks, timeout, unit)} 一次性等待所有任务，整体超时一次到位（避免逐引擎串行
	 * {@code future.get(timeout)} 导致总耗时放大到 N×T）。 超时后未完成的 future 由 {@code invokeAll} 自动
	 * {@code cancel(true)}，无需手动取消。
	 * </p>
	 * <p>
	 * 单引擎的 HTTP 超时由其 OkHttp callTimeout 控制（在 {@link SerpSearchEngine} 构造时固化）， 聚合层的
	 * {@code aggregateTimeoutSeconds} 是兜底，防止某个引擎卡死拖垮整个聚合。
	 * </p>
	 * @param aggregateTimeoutSeconds 聚合总超时（秒，从 megaCfg 读取，支持运行时 PATCH 热更新）
	 */
	private List<EngineResult> searchConcurrently(String query, int perEngineCount, List<SearchEngine> activeEngines,
			long aggregateTimeoutSeconds) {
		// 每个引擎一个 Callable，invokeAll 返回的 Future 顺序与 tasks 顺序一致
		List<Callable<EngineResult>> tasks = new ArrayList<>(activeEngines.size());
		for (SearchEngine engine : activeEngines) {
			tasks.add(() -> invokeEngine(engine, query, perEngineCount));
		}

		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			// invokeAll(timeout) 语义：超时后未完成的 task 自动 cancel(true)，已完成的 task 保留结果
			List<Future<EngineResult>> futures = executor.invokeAll(tasks, aggregateTimeoutSeconds, TimeUnit.SECONDS);

			List<EngineResult> results = new ArrayList<>(activeEngines.size());
			for (int i = 0; i < futures.size(); i++) {
				SearchEngine engine = activeEngines.get(i);
				Future<EngineResult> future = futures.get(i);
				if (future.isCancelled()) {
					// 超时被 cancel 的任务，记录为 TimeoutException
					results.add(new EngineResult(engine.name(), null,
							new TimeoutException("引擎 " + engine.name() + " 聚合超时（>" + aggregateTimeoutSeconds + "s）")));
					continue;
				}
				try {
					results.add(future.get());
				}
				catch (ExecutionException e) {
					// invokeEngine 内部已捕获所有异常为 EngineResult，理论上不会走到这里；
					// 防御性兜底，把 ExecutionException 的 cause 包装成 EngineResult
					Throwable cause = e.getCause() != null ? e.getCause() : e;
					results.add(new EngineResult(engine.name(), null, cause));
				}
			}
			return results;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			// 聚合器被中断，所有引擎记为失败
			List<EngineResult> results = new ArrayList<>(activeEngines.size());
			for (SearchEngine engine : activeEngines) {
				results.add(new EngineResult(engine.name(), null, new InterruptedException("聚合搜索被中断")));
			}
			return results;
		}
	}

	/**
	 * 调用单个引擎，捕获所有异常为 EngineResult.error。
	 */
	private EngineResult invokeEngine(SearchEngine engine, String query, int perEngineCount) {
		try {
			List<SearchResult> results = engine.search(query, perEngineCount);
			return new EngineResult(engine.name(), results, null);
		}
		catch (Exception e) {
			return new EngineResult(engine.name(), null, e);
		}
	}

	/**
	 * 聚类去重 + score 排序 + 重排 rank。
	 * <p>
	 * 复刻 OpenSerp {@code core/clusters.go} 算法：
	 * <ol>
	 * <li>按归一化 URL 聚类，同一 URL 的多个引擎结果合并到一个 cluster</li>
	 * <li>cluster score = sum(1/rank for each occurrence) / enginesQueried，封顶 1.0</li>
	 * <li>按 score 降序、bestRank 升序排序</li>
	 * <li>从每个 cluster 取 bestRank 最小的 occurrence 作为代表结果</li>
	 * <li>重新分配 1..N rank</li>
	 * </ol>
	 * </p>
	 * <p>
	 * <b>rank<=0 兜底</b>：bestRank 与 score 两处计算统一按 rank<=0 → 1 兜底，与 OpenSerp
	 * clusters.go:50-53 一致。
	 * </p>
	 * @param allResults 所有成功引擎的结果汇总
	 * @param enginesQueried 实际查询的引擎数（用于 score 归一化）
	 * @return 聚类排序后的结果列表
	 */
	// 包级可见：供同包测试类（MegaSearchProviderTest）直接验证聚类算法，避免反射
	static List<SearchResult> aggregateAndRank(List<SearchResult> allResults, int enginesQueried) {
		Map<String, Cluster> clusters = new LinkedHashMap<>();
		for (SearchResult r : allResults) {
			String key = normalizeUrl(r.url());
			if (key.isEmpty()) {
				continue;
			}
			Cluster cluster = clusters.computeIfAbsent(key, k -> new Cluster());
			cluster.occurrences.add(r);
			// bestRank 统一按 rank<=0 → 1 兜底，与 score 计算保持一致
			int rank = (r.rank() == null || r.rank() <= 0) ? 1 : r.rank();
			if (cluster.bestRank == 0 || rank < cluster.bestRank) {
				cluster.bestRank = rank;
			}
		}

		for (Cluster cluster : clusters.values()) {
			double score = 0;
			for (SearchResult r : cluster.occurrences) {
				// rank<=0 按 1 兜底（与 OpenSerp clusters.go:50-53 一致）
				int rank = (r.rank() == null || r.rank() <= 0) ? 1 : r.rank();
				score += 1.0 / rank;
			}
			score = Math.min(1.0, score / enginesQueried);
			cluster.score = Math.round(score * 100) / 100.0;
		}

		List<Cluster> sorted = new ArrayList<>(clusters.values());
		sorted.sort(Comparator.comparingDouble((Cluster c) -> c.score).reversed().thenComparingInt(c -> c.bestRank));

		List<SearchResult> result = new ArrayList<>(sorted.size());
		int rank = 0;
		for (Cluster cluster : sorted) {
			SearchResult best = cluster.occurrences.stream()
				.min(Comparator.comparingInt(r -> r.rank() == null ? Integer.MAX_VALUE : r.rank()))
				.orElse(cluster.occurrences.getFirst());
			rank++;
			result.add(new SearchResult(best.title(), best.url(), best.snippet(), best.content(), rank));
		}
		return result;
	}

	/** 跟踪参数黑名单（与 OpenSerp {@code normalizeURL} 删除列表一致），归一化时剥离 */
	private static final Set<String> TRACKING_PARAMS = Set.of("utm_source", "utm_medium", "utm_campaign", "utm_term",
			"utm_content", "fbclid", "gclid", "msclkid", "ref", "_ga");

	/**
	 * URL 归一化：scheme + 小写 host + path（去 trailing slash）+ 删跟踪参数后的 query，忽略 fragment。
	 * <p>
	 * 复刻 OpenSerp {@code response_builder.go:normalizeURL}：scheme/host 小写、删跟踪参数、去末尾斜杠。
	 * 同一页面的不同跟踪参数（如 utm_source）归一化后相同，提升聚类去重效果。
	 * </p>
	 * <p>
	 * ponytail 天花板：不解包 Bing 跳转 URL（{@code bing.com/ck/a?u=a1<base64>}）， 百度重定向 URL 由各引擎
	 * Parser 通过 mu= 属性在解析阶段提前规避；Bing 跳转 URL 需 base64url 解码，暂不实现。
	 * </p>
	 */
	static String normalizeUrl(String rawUrl) {
		if (rawUrl == null || rawUrl.isBlank()) {
			return "";
		}
		try {
			URI uri = URI.create(rawUrl);
			String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
			String host = uri.getHost() != null ? uri.getHost().toLowerCase() : "";
			String path = uri.getPath() != null ? uri.getPath() : "";
			if (path.endsWith("/")) {
				path = path.substring(0, path.length() - 1);
			}
			String normalized = scheme + "://" + host + path;
			String query = stripTrackingParams(uri.getQuery());
			if (!query.isEmpty()) {
				normalized += "?" + query;
			}
			return normalized;
		}
		catch (Exception e) {
			return rawUrl.toLowerCase();
		}
	}

	/** 剥离跟踪参数，保留有效 query 键值对 */
	private static String stripTrackingParams(String query) {
		if (query == null || query.isEmpty()) {
			return "";
		}
		return Arrays.stream(query.split("&")).filter(kv -> {
			int eq = kv.indexOf('=');
			String key = eq >= 0 ? kv.substring(0, eq) : kv;
			return !TRACKING_PARAMS.contains(key.toLowerCase());
		}).collect(Collectors.joining("&"));
	}

	/** 单引擎调用结果（成功或失败） */
	private record EngineResult(String engineName, List<SearchResult> results, Throwable error) {
	}

	/**
	 * {@link #resolveActiveEngines} 的解析结果。
	 * <p>
	 * 同时携带 {@code active}（启用的引擎实例）和 {@code configuredNames}（yml 中配置的引擎名集合）， 供调用方在 active
	 * 为空时直接复用 configuredNames 构造异常消息，避免再次遍历 {@code serpEngines()}。
	 * </p>
	 */
	private record ResolvedEngines(List<SearchEngine> active, Set<String> configuredNames) {
	}

	/** 聚类中间态 */
	private static class Cluster {

		final List<SearchResult> occurrences = new ArrayList<>();

		int bestRank = 0;

		double score = 0;

	}

	/** 聚合搜索异常（所有引擎均失败时抛出） */
	public static class MegaSearchException extends RuntimeException {

		@Serial
		private static final long serialVersionUID = 1L;

		public MegaSearchException(String message) {
			super(message);
		}

	}

}
