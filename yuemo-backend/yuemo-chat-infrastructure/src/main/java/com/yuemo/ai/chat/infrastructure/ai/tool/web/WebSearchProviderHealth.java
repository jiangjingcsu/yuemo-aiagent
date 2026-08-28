package com.yuemo.ai.chat.infrastructure.ai.tool.web;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.model.configuration.WebConfigChangedEvent;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Web 搜索 provider 启动时一次性健康探测 + 可用性缓存。
 * <p>
 * 仅在应用启动时（{@link #start()}）并发探测一次 SearXNG / Bocha 的可用性， 将结果写入
 * {@link #available} 缓存供 {@code WebSearchToolExecutor} 降级链路查询。
 * Mega 不参与探针（无外部依赖，永远可用）。
 * </p>
 *
 * <p>
 * <b>不再周期性探针</b>：原实现按 {@code intervalMs} 周期调度探针维护缓存， 现已简化为启动时一次性探测——
 * 探针周期内的实时故障不会反映到缓存，由调用方 try-catch 兜底降级（实际调用失败时也走降级）。
 * </p>
 *
 * <p>
 * 探针流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["@PostConstruct 启动"] --> B["派发虚拟线程并发探针一次"]
 *     B --> C["并发 ping 所有需探针的 provider"]
 *     C --> D{"ping 是否成功?"}
 *     D -- 是 --> E["available.put(type, true)"]
 *     D -- 否 --> F["available.put(type, false)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class WebSearchProviderHealth {

	/** 探针对象：Mega 不参与探针（永远可用），所以仅注入按 type 索引的需探针 provider 列表 */
	private final Map<WebSearchProviderType, WebSearchProvider> probeTargets;

	/**
	 * 可用性缓存：ConcurrentHashMap 保证 probeOne 写入与 isAvailable 读取的线程安全。
	 * <p>
	 * 构造函数初始化为全部不可用，避免 isAvailable 的 null 检查； @PostConstruct 启动后一次性探针填充真实状态。
	 * </p>
	 */
	private final Map<WebSearchProviderType, Boolean> available = new ConcurrentHashMap<>();

	/**
	 * 构造 WebSearchProviderHealth。
	 * <p>
	 * ponytail: 通过 Spring 自动收集所有 {@link WebSearchProvider} Bean，按
	 * {@link WebSearchProvider#name()} 索引后过滤掉
	 * {@link WebSearchProviderType#MEGA}（无外部依赖，永远可用，探针无意义）。 新增 provider 默认会被纳入探针；若新增
	 * provider 也属 "永远可用"，应在此处显式排除或在调用方直接跳过 health 检查。
	 * </p>
	 * @param providers 所有已注册的 WebSearchProvider Bean
	 * @param configPort 工具配置端口（保留入参以兼容现有 Spring 注入，运行时不再读取 health 配置）
	 */
	public WebSearchProviderHealth(List<WebSearchProvider> providers, ToolConfigPort configPort) {
		// ponytail: configPort 入参保留以维持 Spring 构造注入签名兼容，启动时一次性探针已不再需要 intervalMs 配置
		this.probeTargets = providers.stream()
			.filter(p -> p.name() != WebSearchProviderType.MEGA)
			.collect(Collectors.toUnmodifiableMap(WebSearchProvider::name, p -> p));
		// 初始化缓存为全部不可用，等待启动时一次性探针填充
		this.probeTargets.keySet().forEach(type -> this.available.put(type, Boolean.FALSE));
	}

	/**
	 * 监听 web 段配置变更，异步重新探针所有 provider 可用性。
	 * <p>
	 * 修复"启动一次性探针 + 不可变缓存"导致的问题：前端配置 searxng/bocha 的 base-url/api-key 后，
	 * {@link #available} 仍沿用启动时的旧探针结果（false），{@code WebSearchToolExecutor} 据此直接跳过该
	 * provider 不尝试，新配置要重启才生效。配置变更后重探针，让新配置立即反映到可用性缓存。
	 * </p>
	 * <p>
	 * 异步虚拟线程执行，不阻塞 PATCH 返回；探针本身是轻量 HTTP 可达性检查（不耗搜索配额），重探针成本可忽略。
	 * </p>
	 */
	@EventListener(WebConfigChangedEvent.class)
	public void onWebConfigChanged(WebConfigChangedEvent event) {
		log.info("[WEB_SEARCH_HEALTH] web 配置变更，重新探针所有 provider");
		Thread.startVirtualThread(() -> {
			try {
				probeAll();
				log.info("[WEB_SEARCH_HEALTH] web 配置变更后重探针完成");
			}
			catch (Exception e) {
				log.warn("[WEB_SEARCH_HEALTH] web 配置变更后重探针异常: {}", e.getMessage());
			}
		});
	}

	/**
	 * 启动时派发虚拟线程并发探针一次，填充可用性缓存，不阻塞应用启动。
	 * <p>
	 * ponytail: 用虚拟线程异步执行探针，避免 @PostConstruct 阻塞应用启动； 探针在独立虚拟线程中跑，单次探针超时由 ping() 内部
	 * OkHttp callTimeout 控制（基于 {@code search.timeoutMs}）。
	 * </p>
	 * <p>
	 * 天花板：探针完成前 isAvailable 全部返回 false（初始值），调用方走 try-catch 兜底降级； 实际调用成功后不会更新缓存，
	 * 但不影响降级链路正确性（缓存只是优化路径，不保证实时性）。
	 * </p>
	 */
	@PostConstruct
	public void start() {
		Thread.startVirtualThread(() -> {
			try {
				probeAll();
				log.info("[WEB_SEARCH_HEALTH] 启动时一次性探针完成，探针对象: {}",
						probeTargets.keySet().stream().map(WebSearchProviderType::code).toList());
			}
			catch (Exception e) {
				log.warn("[WEB_SEARCH_HEALTH] 启动时一次性探针异常: {}", e.getMessage());
			}
		});
	}

	/**
	 * 查询 provider 当前是否可用（读缓存，零延迟）。
	 * <p>
	 * 调用方应在 try-catch 中实际调用 provider，若调用失败也走降级（兜底探针缓存与实时状态的偏差）。
	 * </p>
	 * @param providerType provider
	 * 类型（{@link WebSearchProviderType#SEARXNG}/{@link WebSearchProviderType#BOCHA}）
	 * @return true 表示启动时探针成功；false 表示不可用或不参与探针
	 */
	public boolean isAvailable(WebSearchProviderType providerType) {
		return available.getOrDefault(providerType, Boolean.FALSE);
	}

	/**
	 * 并发探针所有 provider，更新可用性缓存。
	 * <p>
	 * ponytail: 用虚拟线程并发探针各 provider，单次探针超时由 ping() 内部 OkHttp callTimeout 控制（基于
	 * {@code search.timeoutMs}，默认 15s）。 等待全部探针完成不限时（try-with-resources 会等所有任务完成才关闭
	 * executor）。
	 * </p>
	 * <p>
	 * 天花板：若 OkHttp 因网络栈异常卡死（极小概率），探针任务永远不结束； 实践中 OkHttp callTimeout 会兜底释放线程，可接受。
	 * </p>
	 */
	private void probeAll() {
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var futures = probeTargets.entrySet()
				.stream()
				.map(e -> executor.submit(() -> probeOne(e.getKey(), e.getValue())))
				.toList();
			// 等待全部探针完成，不限时；探针超时由 ping() 内部 OkHttp callTimeout 控制
			for (var f : futures) {
				try {
					f.get();
				}
				catch (InterruptedException ie) {
					// 应用关闭时虚拟线程被中断，恢复中断状态并提前退出
					Thread.currentThread().interrupt();
					return;
				}
				catch (Exception ignored) {
					// probeOne 已 try-catch 所有异常，理论上不会抛 ExecutionException
				}
			}
		}
	}

	/**
	 * 探针单个 provider，更新缓存。
	 * <p>
	 * 1 次失败即标记不可用，1 次成功即恢复。仅在状态从可用 → 不可用时打印 warn，避免周期性噪音。
	 * </p>
	 */
	private void probeOne(WebSearchProviderType type, WebSearchProvider provider) {
		try {
			provider.ping();
			available.put(type, Boolean.TRUE);
			if (log.isDebugEnabled()) {
				log.debug("[WEB_SEARCH_HEALTH] provider={} 探针成功", type.code());
			}
		}
		catch (Exception e) {
			boolean wasAvailable = available.getOrDefault(type, Boolean.FALSE);
			available.put(type, Boolean.FALSE);
			if (wasAvailable) {
				log.warn("[WEB_SEARCH_HEALTH] provider={} 探针失败，标记为不可用: {}", type.code(), e.getMessage());
			}
			else {
				log.info("[WEB_SEARCH_HEALTH] provider={} 启动探针失败，标记为不可用: {}", type.code(), e.getMessage());
			}
		}
	}

}
