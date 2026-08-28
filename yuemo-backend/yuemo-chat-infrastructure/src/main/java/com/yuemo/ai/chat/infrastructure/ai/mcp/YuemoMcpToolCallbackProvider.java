package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

import lombok.extern.slf4j.Slf4j;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/**
 * MCP 工具回调提供者：把已连接 MCP server 的工具暴露为 Spring AI {@link ToolCallback}。
 *
 * <p>
 * 装饰 {@link YuemoMcpClientManager}：从 {@link YuemoMcpClientManager#connectedClients()} 拿到所有已连接的
 * {@link McpSyncClient}， 用 {@link McpToolCallbackWrapper} 直接持有 client 构造每个工具的回调，按 {@code mcp__{server}__{tool}}
 * 命名约定加前缀。
 * </p>
 *
 * <p>
 * 缓存策略（照搬 Spring AI {@code SyncMcpToolCallbackProvider}）： {@code volatile invalidateCache +
 * ReentrantLock} double-check 模式。 {@link YuemoMcpClientManager} 在 connect/disconnect/remove 时发布
 * {@link McpToolsChanged} 事件， 本类通过 {@link EventListener} 注解监听该事件后失效缓存，下次
 * {@link #getMcpToolCallbacks()} 时重新拉取。
 * </p>
 * <p>
 * 用 {@link EventListener} 注解而非 {@code ApplicationListener<McpToolsChanged>}： 因为
 * {@link McpToolsChanged} 是 record（不能继承 {@code ApplicationEvent}）， 而 Spring 4.2+ 的
 * {@link EventListener} 注解支持任意事件类型。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["getMcpToolCallbacks()"] --> B{"invalidateCache?"}
 *     B -- 是 --> C["lock.lock()"]
 *     C --> D{"再次检查 invalidateCache?"}
 *     D -- 是 --> E["manager.connectedClients()"]
 *     E --> F["每个 client.listTools()"]
 *     F --> G["每个 tool → McpToolCallbackWrapper(client, tool)"]
 *     G --> H["cachedToolCallbacks = 列表"]
 *     H --> I["invalidateCache = false"]
 *     D -- 否 --> J["返回 cachedToolCallbacks"]
 *     B -- 否 --> J
 *     C --> K["lock.unlock()"]
 *     I --> K
 *     K --> J
 * ```
 * @formatter:on
 *
 * <p>
 * 工具命名：与 {@link YuemoMcpClientManager#fetchTools} 一致使用 {@code mcp__{sanitize(serverName)}__{toolName}}
 * 前缀，保证 Agent 黑名单、前端展示、工具调用链路三方命名统一。
 * </p>
 */
@Slf4j
@Component
public class YuemoMcpToolCallbackProvider {

	private final YuemoMcpClientManager clientManager;

	/** 工具输出外置存储（大文本截断），由 {@link McpToolCallbackWrapper} 使用 */
	private final ToolOutputStore toolOutputStore;

	/**
	 * Jackson 3.x ObjectMapper（用于解析 delegate 返回的 JSON），由 {@link McpToolCallbackWrapper}
	 * 使用
	 */
	private final ObjectMapper objectMapper;

	/** 会话路径缓存（由 {@link McpToolCallbackWrapper} 用于反查 parentSessionId） */
	private final SessionPathCache sessionPathCache;

	/** 缓存失效标记（volatile 保证可见性） */
	private volatile boolean invalidateCache = true;

	/** 缓存的工具回调列表 */
	private volatile List<ToolCallback> cachedToolCallbacks = List.of();

	/**
	 * 声明了 {@code _meta.alwaysLoad=true} 的 MCP 工具名集合（永不隐藏，固定注入 tools 数组）。
	 * <p>
	 * 与 {@link #cachedToolCallbacks} 同生命周期：缓存重建时一并刷新，保证两侧口径一致。
	 * </p>
	 */
	private volatile Set<String> alwaysLoadToolNames = Set.of();

	/** 重建缓存时的锁（double-check 模式） */
	private final ReentrantLock lock = new ReentrantLock();

	public YuemoMcpToolCallbackProvider(YuemoMcpClientManager clientManager, ToolOutputStore toolOutputStore,
			ObjectMapper objectMapper, SessionPathCache sessionPathCache) {
		this.clientManager = clientManager;
		this.toolOutputStore = toolOutputStore;
		this.objectMapper = objectMapper;
		this.sessionPathCache = sessionPathCache;
	}

	/**
	 * 获取所有已连接 MCP server 的工具回调（带缓存）。
	 * @return 工具回调列表（不为 null；无 MCP server 连接时为空列表）
	 */
	public List<ToolCallback> getMcpToolCallbacks() {
		if (this.invalidateCache) {
			this.lock.lock();
			try {
				if (this.invalidateCache) {
					rebuildCache();
					this.invalidateCache = false;
				}
			}
			finally {
				this.lock.unlock();
			}
		}
		return this.cachedToolCallbacks;
	}

	/**
	 * 按白名单获取 MCP 工具回调。
	 * <p>
	 * 与
	 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.ToolCallbackProvider#getTools(Set)}
	 * 语义一致： 白名单中不存在的工具静默跳过。
	 * </p>
	 * @param allowedNames 允许使用的工具名集合（含 {@code mcp__} 前缀）
	 * @return 过滤后的工具回调列表
	 */
	public List<ToolCallback> getMcpToolCallbacks(Set<String> allowedNames) {
		List<ToolCallback> all = getMcpToolCallbacks();
		List<ToolCallback> filtered = new ArrayList<>(all.size());
		for (ToolCallback cb : all) {
			String name = cb.getToolDefinition().name();
			if (allowedNames.contains(name)) {
				filtered.add(cb);
			}
		}
		return filtered;
	}

	/**
	 * 监听 {@link McpToolsChanged} 事件，失效缓存。
	 * <p>
	 * {@link YuemoMcpClientManager} 在 connect/disconnect/remove 时发布此事件。 收到后标记
	 * {@code invalidateCache = true}，下次 {@link #getMcpToolCallbacks()} 时重建。
	 * </p>
	 */
	@EventListener
	public void onToolsChanged(McpToolsChanged event) {
		log.info("[MCP-PROVIDER] 工具变更事件: server={}, 失效缓存", event.serverName());
		this.invalidateCache = true;
	}

	/**
	 * 重建缓存：从 {@link YuemoMcpClientManager#connectedClients()} 拉取所有已连接 server 的工具。
	 * <p>
	 * 调用方持有 {@link #lock}。单 server 拉取失败不阻止其他 server 的工具入列表（捕获异常后 warn 跳过）。
	 * </p>
	 */
	private void rebuildCache() {
		Map<String, McpSyncClient> clients = clientManager.connectedClients();
		if (clients.isEmpty()) {
			this.cachedToolCallbacks = List.of();
			log.info("[MCP-PROVIDER] 无已连接 server，缓存为空");
			return;
		}
		List<ToolCallback> result = new ArrayList<>();
		Set<String> alwaysLoad = new HashSet<>();
		for (var entry : clients.entrySet()) {
			String serverName = entry.getKey();
			McpSyncClient client = entry.getValue();
			try {
				// McpSyncClient.listTools() 内部调 Mono.block()，在 reactor-http-nio 线程上会抛异常。
				// 包装到虚拟线程执行，规避 Reactor 的 non-blocking 线程检查。
				List<McpSchema.Tool> tools = McpBlockingGuard.callOnVirtualThread(() -> client.listTools().tools());
				for (McpSchema.Tool tool : tools) {
					// McpToolCallbackWrapper 直接持有 McpSyncClient，绕过 SyncMcpToolCallback 的
					// JSON
					// 序列化往返（callTool → toJson → readTree），直接用 result.content() 拿
					// List<Content>
					String prefixedName = McpToolInfo.prefixedName(serverName, tool.name());
					// 隐藏工具判定：_meta.alwaysLoad=true 的 MCP 工具永不隐藏（对齐 claude-code）
					if (isAlwaysLoadMeta(tool)) {
						alwaysLoad.add(prefixedName);
					}
					ToolCallback callback = new McpToolCallbackWrapper(client, tool, serverName, prefixedName,
							toolOutputStore, objectMapper, sessionPathCache);
					result.add(callback);
				}
				log.info("[MCP-PROVIDER] server={} 贡献 {} 个工具", serverName, tools.size());
			}
			catch (Exception e) {
				log.warn("[MCP-PROVIDER] 拉取 server={} 工具失败: {}", serverName, e.getMessage());
			}
		}
		// 对 MCP 工具回调按工具名（mcp__ 前缀名）字典序排序，保证 tools 数组顺序跨重启稳定。
		// 此前按 clients.entrySet()（HashMap）遍历生成列表，迭代顺序依赖 hash 桶布局，重启后漂移，
		// 导致发送给 LLM 的 tools 数组中 MCP 工具顺序不稳定、KV 缓存前缀频繁失效。
		this.cachedToolCallbacks = result.stream()
			.sorted(Comparator.comparing(cb -> cb.getToolDefinition().name()))
			.toList();
		this.alwaysLoadToolNames = Set.copyOf(alwaysLoad);
		log.info("[MCP-PROVIDER] 缓存重建完成，共 {} 个 MCP 工具，其中 alwaysLoad=true {} 个，按工具名字典序稳定排序",
				this.cachedToolCallbacks.size(), this.alwaysLoadToolNames.size());
	}

	/**
	 * 判断指定 MCP 工具是否声明了 {@code _meta.alwaysLoad=true}（永不隐藏）。
	 * <p>
	 * 供 {@code OrchestratorStreamCallbacks.isCoreOrAlwaysLoad} 在隐藏工具功能开启时判定 MCP 工具是否固定注入。
	 * 未连接的 server 或未声明的工具名返回 false（按隐藏处理）。
	 * </p>
	 * @param toolName 带前缀的 MCP 工具名（如 {@code mcp__server__tool}）
	 * @return true 表示该 MCP 工具声明了 alwaysLoad=true，永不隐藏
	 */
	public boolean isAlwaysLoad(String toolName) {
		return alwaysLoadToolNames.contains(toolName);
	}

	/**
	 * 从 {@link McpSchema.Tool#meta()} 读取 {@code alwaysLoad} 标记。
	 * <p>
	 * meta 为 null 或未声明 alwaysLoad 时按 false 处理（隐藏）。Boolean 装箱用 {@code Boolean.TRUE.equals}
	 * 判等，兼容 {@code null} 与拆箱 NPE。
	 * </p>
	 * @param tool MCP 工具元数据
	 * @return true 表示声明了 alwaysLoad=true
	 */
	private boolean isAlwaysLoadMeta(McpSchema.Tool tool) {
		Map<String, Object> meta = tool.meta();
		if (meta == null) {
			return false;
		}
		Object value = meta.get("alwaysLoad");
		return Boolean.TRUE.equals(value);
	}

}
