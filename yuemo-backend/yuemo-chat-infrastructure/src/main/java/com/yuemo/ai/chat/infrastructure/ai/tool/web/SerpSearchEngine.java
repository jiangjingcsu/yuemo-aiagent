package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web.Search.SerpEngineConfig;

/**
 * 配置驱动的通用 SERP 搜索引擎(基于 {@link AbstractSearchEngine})。
 * <p>
 * 替代原 {@code BaiduSearchEngine}/{@code BingSearchEngine}/{@code SogouSearchEngine}/{@code So360SearchEngine}
 * 四个独立引擎类。所有引擎差异通过 {@link SerpEngineConfig} 表达,本类按配置内容统一处理:
 * <ul>
 * <li>{@link #buildUrl(String)}: 用 {@link SerpEngineConfig#baseUrl()} + {@link SerpEngineConfig#queryParam()}
 * + {@link SerpEngineConfig#extraParams()} 拼接 URL</li>
 * <li>{@link #parse(String)}: 委托给配置驱动的 {@link SerpParser}</li>
 * <li>{@link #userAgent()}: 读 {@link SerpEngineConfig#userAgent()}</li>
 * <li>{@link #engineDisplayName()} / {@link #logPrefix()}: 读 {@link SerpEngineConfig#displayName()}</li>
 * <li>{@link #newException(String)} / {@link #blockedException(String)}: 返回 {@link SerpSearchException}</li>
 * </ul>
 * </p>
 *
 * <p>
 * 注册机制: 由 {@code MegaSearchProvider} 消费 {@link ToolConfigPort.Web.Search#serpEngines()} 配置列表,
 * 按需构建本类实例并按 {@link SerpEngineConfig#name()} 缓存。 不使用 {@code @Component} 注解
 * (配置驱动的实例无法用 Spring 静态注册,且实例生命周期由聚合器管理)。
 * </p>
 *
 * <p>
 * 调用流程继承 {@link AbstractSearchEngine#search(String, int)} 模板方法,本类仅实现 6 个抽象方法:
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["search(query, count) 继承模板方法"] --> B["applyAntiCrawlDelay 基类统一延迟"]
 *     B --> C["buildUrl(query) 配置拼接"]
 *     C --> D["resolveUserAgent 基类统一 UA 轮换"]
 *     D --> E["OkHttp GET 基类统一请求"]
 *     E --> F{"HTTP 200?"}
 *     F -- 否 --> G["classifyHttpError 抛 SerpSearchException(reason=BLOCKED/HTTP_ERROR)"]
 *     F -- 是 --> H["parse(body) 委托 SerpParser"]
 *     H --> I["按 count 截断"]
 *     I --> J["返回 List<SearchResult>"]
 * ```
 * @formatter:on
 */
public final class SerpSearchEngine extends AbstractSearchEngine {

	/** 引擎配置(提供 baseUrl/queryParam/extraParams/selectors 等) */
	private final SerpEngineConfig config;

	/** 配置驱动的 HTML 解析器(每个引擎实例独立持有) */
	private final SerpParser parser;

	/**
	 * 构造引擎。
	 * @param configPort 工具配置端口(透传给基类,用于读取 connectTimeoutCapMs/antiCrawl 等)
	 * @param config 引擎配置
	 */
	public SerpSearchEngine(ToolConfigPort configPort, SerpEngineConfig config) {
		super(configPort, resolveTimeoutMs(configPort, config), configPort.web().search().antiCrawl().delayMinMs(),
				configPort.web().search().antiCrawl().delayMaxMs());
		this.config = config;
		this.parser = new SerpParser(config);
	}

	/**
	 * 解析引擎超时:优先用 {@link SerpEngineConfig#timeoutMs()},为 null 或 0 时回退到
	 * {@link ToolConfigPort.Web.Search#timeoutMs()}。
	 */
	private static int resolveTimeoutMs(ToolConfigPort configPort, SerpEngineConfig config) {
		Integer engineTimeout = config.timeoutMs();
		if (engineTimeout != null && engineTimeout > 0) {
			return engineTimeout;
		}
		return configPort.web().search().timeoutMs();
	}

	@Override
	public String name() {
		return config.name();
	}

	@Override
	protected String buildUrl(String query) {
		// ponytail: 用 LinkedHashMap 保证 queryParam 在前、extraParams 在后,便于日志可读
		Map<String, String> params = new LinkedHashMap<>();
		params.put(config.queryParam(), query);
		if (config.extraParams() != null) {
			params.putAll(config.extraParams());
		}
		return buildUrlWithQuery(config.baseUrl(), params);
	}

	@Override
	protected List<SearchResult> parse(String body) {
		return parser.parse(body);
	}

	@Override
	protected String userAgent() {
		return config.userAgent();
	}

	@Override
	protected String logPrefix() {
		// 用 displayName 作为日志前缀（如"百度"/"必应"），中文可读性优于英文标识
		return config.displayName();
	}

	@Override
	protected String engineDisplayName() {
		return config.displayName();
	}

	@Override
	protected RuntimeException newException(String message) {
		// 调用场景为 classifyHttpError 的 default 分支（302/400/404 等非封锁类 HTTP 错误），用 HTTP_ERROR
		// 更贴切
		return new SerpSearchException(SerpSearchException.Reason.HTTP_ERROR, message);
	}

	/**
	 * 封锁类异常(401/403/429/5xx)统一返回 {@link SerpSearchException}(reason=BLOCKED)。
	 * <p>
	 * 取代原 {@code BaiduSearchEngine.blockedException} 返回 {@code BaiduBlockedException}
	 * 的硬编码逻辑, 现在通过 reason 字段保留语义区分,调用方按 {@link SerpSearchException#reason()} 判断。
	 * </p>
	 */
	@Override
	protected RuntimeException blockedException(String message) {
		return new SerpSearchException(SerpSearchException.Reason.BLOCKED, message);
	}

}
