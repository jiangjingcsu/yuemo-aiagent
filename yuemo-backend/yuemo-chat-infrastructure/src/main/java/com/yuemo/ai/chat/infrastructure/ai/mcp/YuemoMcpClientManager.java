package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceContent;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceTemplate;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerInstructions;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpClientManager;
import com.yuemo.ai.chat.domain.port.registry.McpRegistry;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * MCP 客户端管理器：实现 {@link McpClientManager} + {@link McpRegistry} 端口。
 *
 * <p>
 * 管理所有 MCP server 的 {@link McpSyncClient} 生命周期、状态机流转与工具列表聚合。 启动时从
 * {@code mcp.json} 加载配置并对 enabled server 发起连接；运行时支持增删/连接/断开/查询。
 * </p>
 *
 * <p>
 * 状态机流转（对齐 opencode MCP）：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["启动 / add(config)"] --> B{"enabled?"}
 *     B -- 否 --> C["DISABLED"]
 *     B -- 是 --> D["CONNECTING"]
 *     D --> E{"create + initialize + listTools"}
 *     E -- 成功 --> F["CONNECTED + tools"]
 *     E -- "401/Unauthorized" --> K["NEEDS_AUTH + needsAuthCache(TTL 15min)"]
 *     E -- "其他异常" --> G["FAILED + error"]
 *     K --> L["OAuth 成功 → clearNeedsAuthCache"]
 *     L --> D
 *     K --> M["缓存未过期再 connect"]
 *     M --> K
 *     F --> N["onclose/断线（非 manualDisconnect）"]
 *     N --> O["ReconnectTask 指数退避 1s→2s→4s→8s→16s"]
 *     O -- 成功 --> F
 *     O -- "5 次失败" --> G
 *     F --> H["POST /disconnect（manualDisconnect=true）"]
 *     H --> C
 *     G --> I["POST /connect"]
 *     I --> D
 *     C --> J["POST /connect"]
 *     J --> D
 * ```
 * @formatter:on
 *
 * <p>
 * 线程安全：{@link #entries} 用 {@link ConcurrentHashMap}；单个 server 的 connect/disconnect 操作
 * 通过 per-name 锁串行化，防止并发连接同一 server 导致子进程泄漏。
 * </p>
 *
 * <p>
 * <b>自动重连触发策略</b>：MCP SDK 2.0.0 的 {@link McpSyncClient} 无 onclose 回调 API，当前由
 * {@link #triggerReconnect(String)} 方法供外部（如 onclose 替代逻辑、健康检查）调用启动 {@link ReconnectTask}；
 * {@link #manualDisconnectFlags} 标志拦截用户主动断开场景的重连。
 * </p>
 *
 * <p>
 * 工具命名：由 {@link McpToolInfo#prefixedName(String, String)} 统一生成
 * {@code mcp__{sanitize(serverName)}__{originalName}}， 与 {@code YuemoMcpToolCallbackProvider} 共用，
 * 保证 Agent 黑名单、前端展示、工具调用链路三方命名统一。
 * </p>
 */
@Slf4j
@Component
public class YuemoMcpClientManager implements McpClientManager, McpRegistry {

	private final McpConfigLoader configLoader;

	private final McpClientFactory clientFactory;

	private final ApplicationEventPublisher eventPublisher;

	/**
	 * 业务配置端口（实时读取 MCP 全局开关，支持运行时 PATCH 热更新）。
	 * <p>
	 * 注入 {@link BusinessConfigPort}（由 {@code BusinessConfigHolder} 实现）， 通过
	 * {@code port.current().mcp().enabled()} 取当前生效开关值。 {@code mcp.enabled} 变化由副作用消费者
	 * （{@code McpConfigChangedListener} 监听 {@code McpConfigChangedEvent}）调用
	 * {@link #reload()} 触发重连/断开。
	 * </p>
	 */
	private final BusinessConfigPort configPort;

	/** OAuth 凭证存储端口（删除 server 时同步清理 token） */
	private final McpAuthPort authPort;

	/** server 名称 → 运行时条目（线程安全） */
	private final Map<String, McpClientEntry> entries = new ConcurrentHashMap<>();

	/**
	 * per-name 可重入锁，防止同一 server 并发 connect/disconnect。
	 * <p>
	 * 使用 {@link ReentrantLock} 而非 {@code synchronized}：本应用运行在虚拟线程池上， {@code synchronized}
	 * 会 pin 平台线程导致调度受限，而 {@link ReentrantLock} 在等待时能正确释放底层线程。
	 * </p>
	 */
	private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

	/** needs-auth 缓存 TTL（分钟）：401 后 15 分钟内不再重试连接，避免对授权服务器反复打 401 */
	private static final long NEEDS_AUTH_TTL_MINUTES = 15L;

	/** 自动重连初始退避（毫秒）：第一次重连前等待 1s */
	private static final long INITIAL_BACKOFF_MS = 1000L;

	/** 自动重连最大退避（毫秒）：单次退避上限 30s，防止指数增长过大 */
	private static final long MAX_BACKOFF_MS = 30_000L;

	/** 自动重连最大尝试次数：5 次失败后置 FAILED */
	private static final int MAX_RECONNECT_ATTEMPTS = 5;

	/**
	 * server 名称 → needs-auth 缓存过期时间（401 后写入，{@link #NEEDS_AUTH_TTL_MINUTES} 分钟内不再重试连接）。
	 * <p>
	 * 缓存命中时 {@link #connectInternal} 直接置 {@link McpConnectionStatus#NEEDS_AUTH} 不发起连接；
	 * OAuth 授权成功后由外部调用 {@link #clearNeedsAuthCache(String)} 清除。
	 * </p>
	 */
	private final Map<String, Instant> needsAuthCache = new ConcurrentHashMap<>();

	/**
	 * server 名称 → 是否用户主动断开（{@code true}=主动 disconnect/remove/shutdown/reload，拦截自动重连）。
	 * <p>
	 * {@link #triggerReconnect(String)} 启动 {@link ReconnectTask} 前先检查此标志；
	 * {@link #connect(String)} 主动连接时清除标志，恢复 onclose 触发重连能力。
	 * </p>
	 */
	private final Map<String, Boolean> manualDisconnectFlags = new ConcurrentHashMap<>();

	/**
	 * 自动重连初始退避（毫秒）。实例字段而非常量，便于测试注入小退避（如 10ms）加速重连循环。 默认值 {@link #INITIAL_BACKOFF_MS}（1s）。
	 */
	long reconnectInitialBackoffMs = INITIAL_BACKOFF_MS;

	public YuemoMcpClientManager(McpConfigLoader configLoader, McpClientFactory clientFactory,
			ApplicationEventPublisher eventPublisher, BusinessConfigPort configPort, McpAuthPort authPort) {
		this.configLoader = configLoader;
		this.clientFactory = clientFactory;
		this.eventPublisher = eventPublisher;
		this.configPort = configPort;
		this.authPort = authPort;
	}

	/**
	 * 启动时加载 mcp.json 并连接所有 enabled server。
	 * <p>
	 * 单个 server 连接失败不阻止其他 server 连接，失败状态记录在 entries 中供前端展示。 全局开关
	 * {@code yuemo.mcp.enabled=false} 时跳过所有连接（仅加载配置，所有 server 置 DISABLED）。
	 * </p>
	 * <p>
	 * 连接逻辑异步派发到虚拟线程，不阻塞应用启动。stdio 类型 server（如 playwright）的 npx 下载 + initialize 最长卡 20
	 * 秒（default-init-timeout-ms），同步连接会让整个 Spring Boot 启动卡死；异步化后启动立即返回， server
	 * 在后台串行连接（保持原有语义：单个失败不阻止其他）。连接未完成期间 entries 可能尚未填充对应 server， 前端查询 MCP 状态会看到部分 server
	 * 尚未就绪，符合"后台连接中"语义。
	 * </p>
	 */
	@PostConstruct
	void init() {
		Map<String, McpServerConfig> servers = configLoader.loadServers();
		if (servers.isEmpty()) {
			log.info("[MCP] mcp.json 无 server 配置，跳过初始化");
			return;
		}
		if (!configPort.current().mcp().enabled()) {
			log.info("[MCP] 全局开关 yuemo.mcp.enabled=false，跳过所有 server 连接（共 {} 个）", servers.size());
			for (McpServerConfig config : servers.values()) {
				entries.put(config.name(), new McpClientEntry(config, null,
						new McpServerStatus(config.name(), McpConnectionStatus.DISABLED, null, 0), List.of(), null));
			}
			return;
		}
		log.info("[MCP] 开始初始化 {} 个 server（异步连接，不阻塞应用启动）", servers.size());
		// 异步串行连接所有 server，保持原有语义：单个失败不阻止其他
		Thread.startVirtualThread(() -> connectEnabledServers(servers));
	}

	/**
	 * 异步串行连接所有 MCP server（由 {@link #init()} 派发到虚拟线程）。
	 * <p>
	 * enabled server 调 {@link #connectInternal} 连接，disabled server 直接登记 DISABLED 状态。 单个
	 * server 连接失败仅记日志，不阻止后续 server 连接。
	 * </p>
	 * @param servers mcp.json 加载的 server 配置（init 阶段已读取，避免二次读盘）
	 */
	private void connectEnabledServers(Map<String, McpServerConfig> servers) {
		for (McpServerConfig config : servers.values()) {
			if (config.enabled()) {
				try {
					connectInternal(config);
				}
				catch (Exception e) {
					log.error("[MCP] 启动时连接 server 失败: {}", config.name(), e);
				}
			}
			else {
				entries.put(config.name(), new McpClientEntry(config, null,
						new McpServerStatus(config.name(), McpConnectionStatus.DISABLED, null, 0), List.of(), null));
				log.info("[MCP] server 已禁用: {}", config.name());
			}
		}
	}

	/**
	 * JVM 关闭时回收所有 client（防止 stdio 子进程泄漏）。
	 */
	@PreDestroy
	void shutdown() {
		log.info("[MCP] 关闭所有 client，共 {} 个", entries.size());
		for (String name : new ArrayList<>(entries.keySet())) {
			// 标记 manualDisconnect 拦截重连（JVM 关闭期间不应触发自动重连）
			manualDisconnectFlags.put(name, true);
			McpClientEntry entry = entries.get(name);
			if (entry != null && entry.client != null) {
				clientFactory.closeGracefully(entry.client, name);
			}
		}
	}

	// ==================== McpClientManager（写操作） ====================

	@Override
	public Map<String, McpServerStatus> status() {
		Map<String, McpServerStatus> result = new LinkedHashMap<>();
		for (var entry : entries.entrySet()) {
			McpClientEntry e = entry.getValue();
			if (e != null) {
				result.put(entry.getKey(), e.status);
			}
		}
		return result;
	}

	@Override
	public Optional<McpServerStatus> getStatus(String name) {
		McpClientEntry entry = entries.get(name);
		return entry != null ? Optional.of(entry.status) : Optional.empty();
	}

	@Override
	public List<McpToolInfo> tools() {
		List<McpToolInfo> all = new ArrayList<>();
		for (McpClientEntry entry : entries.values()) {
			if (entry != null && entry.status.status() == McpConnectionStatus.CONNECTED) {
				all.addAll(entry.tools);
			}
		}
		return all;
	}

	@Override
	public McpServerStatus add(McpServerConfig config) {
		// 持久化配置
		configLoader.saveServer(config);
		// 连接（若 enabled）
		if (config.enabled()) {
			connectInternal(config);
		}
		else {
			entries.put(config.name(), new McpClientEntry(config, null,
					new McpServerStatus(config.name(), McpConnectionStatus.DISABLED, null, 0), List.of(), null));
		}
		return currentStatus(config.name());
	}

	@Override
	public McpServerStatus connect(String name) {
		McpServerConfig config = getServer(name)
			.orElseThrow(() -> new IllegalArgumentException("MCP server 不存在: " + name));
		ReentrantLock lock = lockFor(name);
		lock.lock();
		try {
			// 用户主动 connect：清除 manualDisconnect 标志，恢复 onclose 触发重连能力
			manualDisconnectFlags.remove(name);
			connectInternal(config);
		}
		finally {
			lock.unlock();
		}
		return currentStatus(name);
	}

	@Override
	public McpServerStatus disconnect(String name) {
		ReentrantLock lock = lockFor(name);
		lock.lock();
		try {
			McpClientEntry entry = entries.get(name);
			if (entry == null) {
				throw new IllegalArgumentException("MCP server 不存在: " + name);
			}
			// 标记 manualDisconnect 拦截 onclose 触发的自动重连
			manualDisconnectFlags.put(name, true);
			if (entry.client != null) {
				clientFactory.closeGracefully(entry.client, name);
			}
			entry.client = null;
			entry.tools = List.of();
			entry.instructions = null;
			entry.status = new McpServerStatus(name, McpConnectionStatus.DISABLED, null, 0);
			publishToolsChanged(name);
			log.info("[MCP] server 已断开: {}", name);
		}
		finally {
			lock.unlock();
		}
		return currentStatus(name);
	}

	@Override
	public void remove(String name) {
		ReentrantLock lock = lockFor(name);
		lock.lock();
		try {
			McpClientEntry entry = entries.remove(name);
			if (entry == null) {
				throw new IllegalArgumentException("MCP server 不存在: " + name);
			}
			// 标记 manualDisconnect 拦截重连，并清理本 server 的 needs-auth 缓存
			manualDisconnectFlags.put(name, true);
			if (entry.client != null) {
				clientFactory.closeGracefully(entry.client, name);
			}
			needsAuthCache.remove(name);
			configLoader.removeServer(name);
			// 同步清理 OAuth token（remote server 删除后凭证不再需要）
			authPort.removeToken(name);
			publishToolsChanged(name);
			log.info("[MCP] server 已删除: {}", name);
		}
		finally {
			lock.unlock();
		}
	}

	// ==================== McpRegistry（只读查询 + reload） ====================

	@Override
	public List<McpServerConfig> listServers() {
		return entries.values()
			.stream()
			.filter(Objects::nonNull)
			.map(e -> e.config)
			.sorted((a, b) -> a.name().compareToIgnoreCase(b.name()))
			.toList();
	}

	@Override
	public Optional<McpServerConfig> getServer(String name) {
		McpClientEntry entry = entries.get(name);
		return entry != null ? Optional.of(entry.config) : Optional.empty();
	}

	/**
	 * 返回所有已连接（CONNECTED）server 的 {@link McpSyncClient} 映射（serverName → client）。
	 * <p>
	 * 供 {@link YuemoMcpToolCallbackProvider} 构造 {@code SyncMcpToolCallback} 使用。
	 * 返回的快照为当前时刻的不可变映射， 调用方拿到后即使 entries 发生变更也不影响已拿到的引用。
	 * </p>
	 * <p>
	 * ponytail: 这里直接返回 MCP SDK 类型（McpSyncClient），因为没有必要再包一层抽象—— provider 和 manager 都在
	 * infra 层同一包内，且 SyncMcpToolCallback.builder() 本身就要求 McpSyncClient 入参。
	 * </p>
	 */
	public Map<String, McpSyncClient> connectedClients() {
		Map<String, McpSyncClient> result = new LinkedHashMap<>();
		for (var entry : entries.entrySet()) {
			McpClientEntry e = entry.getValue();
			if (e != null && e.client != null && e.status.status() == McpConnectionStatus.CONNECTED) {
				result.put(entry.getKey(), e.client);
			}
		}
		return result;
	}

	/**
	 * 重新加载 mcp.json 并重连所有 enabled server。
	 * <p>
	 * 策略：先关闭所有现有 client，再从 mcp.json 重新加载配置并连接。 进行中的请求不受影响（旧 client 已关闭但引用仍在，新请求拿到新
	 * client）。
	 * </p>
	 */
	@Override
	public void reload() {
		log.info("[MCP] reload 触发，关闭所有 client 并重新加载配置");
		// 关闭所有现有 client（标记 manualDisconnect 拦截关闭期间的重连）
		for (String name : new ArrayList<>(entries.keySet())) {
			McpClientEntry entry = entries.get(name);
			if (entry != null && entry.client != null) {
				manualDisconnectFlags.put(name, true);
				clientFactory.closeGracefully(entry.client, name);
			}
		}
		entries.clear();
		// 清理重连相关状态，让 init() 重新建立的连接可正常触发重连
		manualDisconnectFlags.clear();
		needsAuthCache.clear();
		// 重新初始化
		init();
	}

	// ==================== 内部实现 ====================

	/**
	 * 连接单个 server（不含 per-name 锁，由调用方加锁）。
	 * <p>
	 * 流程：CONNECTING → create + initialize + listTools + getServerInstructions → CONNECTED
	 * / NEEDS_AUTH / FAILED。
	 * </p>
	 * <p>
	 * <b>needs-auth 缓存入口检查</b>：方法入口先查 {@link #needsAuthCache}，若未过期直接置
	 * {@link McpConnectionStatus#NEEDS_AUTH} 不发起连接（避免对授权服务器反复打 401）； OAuth 授权成功后由
	 * {@link #clearNeedsAuthCache(String)} 清缓存。
	 * </p>
	 * <p>
	 * <b>401 识别</b>：catch 块调 {@link #isNeedsAuthException(Throwable)} 检测异常 message/cause
	 * 链是否含 401/Unauthorized 关键字（覆盖 MCP SDK 包装异常 + 测试注入场景）。命中则置 NEEDS_AUTH + 写缓存
	 * （{@link #NEEDS_AUTH_TTL_MINUTES} 分钟）；否则置 FAILED。
	 * </p>
	 * <p>
	 * <b>instructions 缓存</b>：连接成功后调用 {@link McpSyncClient#getServerInstructions()} 读取
	 * server 在 initialize 响应中返回的 instructions 文本，缓存到 {@link McpClientEntry#instructions}
	 * 字段。 供 {@link #instructions()} 方法注入 system prompt 使用。读取失败不影响连接（降级为 null，不注入）。
	 * </p>
	 */
	private void connectInternal(McpServerConfig config) {
		String name = config.name();
		// 入口检查 needs-auth 缓存：未过期直接置 NEEDS_AUTH 不发起连接（避免对授权服务器反复打 401）
		Instant authExpiry = needsAuthCache.get(name);
		if (authExpiry != null && authExpiry.isAfter(Instant.now())) {
			entries.put(name,
					new McpClientEntry(config, null,
							new McpServerStatus(name, McpConnectionStatus.NEEDS_AUTH, "需授权（needs-auth 缓存未过期）", 0),
							List.of(), null));
			log.info("[MCP] server needs-auth 缓存命中，跳过连接: name={}", name);
			return;
		}
		// 缓存已过期或不存在，清理后继续连接
		needsAuthCache.remove(name);

		// 先标记 CONNECTING
		entries.put(name, new McpClientEntry(config, null,
				new McpServerStatus(name, McpConnectionStatus.CONNECTING, null, 0), List.of(), null));

		try {
			McpSyncClient client = clientFactory.create(config);
			List<McpToolInfo> tools = fetchTools(client, name);
			String instructions = fetchInstructions(client);
			entries.put(name, new McpClientEntry(config, client,
					new McpServerStatus(name, McpConnectionStatus.CONNECTED, null, tools.size()), tools, instructions));
			publishToolsChanged(name);
			log.info("[MCP] server 已连接: name={}, tools={}, hasInstructions={}", name, tools.size(),
					instructions != null);
		}
		catch (Exception e) {
			if (isNeedsAuthException(e)) {
				// 401/Unauthorized：置 NEEDS_AUTH + 写 needs-auth 缓存（TTL 15 分钟）
				needsAuthCache.put(name, Instant.now().plusSeconds(NEEDS_AUTH_TTL_MINUTES * 60));
				String error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
				entries.put(name, new McpClientEntry(config, null,
						new McpServerStatus(name, McpConnectionStatus.NEEDS_AUTH, error, 0), List.of(), null));
				publishToolsChanged(name);
				log.warn("[MCP] server 需授权（401/Unauthorized）: name={}, error={}", name, error);
			}
			else {
				String error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
				entries.put(name, new McpClientEntry(config, null,
						new McpServerStatus(name, McpConnectionStatus.FAILED, error, 0), List.of(), null));
				// 通知前端刷新状态（与 disconnect 一致：状态变更即发布事件，工具列表可能未变但前端需感知 FAILED）
				publishToolsChanged(name);
				log.error("[MCP] server 连接失败: name={}, error={}", name, error, e);
			}
		}
	}

	/**
	 * 判断异常是否为 401/Unauthorized（需授权）。
	 * <p>
	 * 遍历异常 message 与 cause 链，命中 "401" 或 "unauthorized" 关键字（不区分大小写）即返回 true。 覆盖 MCP SDK
	 * 包装异常（message 含 401）与测试注入的 RuntimeException 场景。
	 * </p>
	 * <p>
	 * ponytail: 仅基于 message 关键字判定，未精确匹配 WebClientResponseException 等异常类型的 statusCode——MCP
	 * SDK 2.0.0 的 transport（HttpClientSseClientTransport）底层用 java.net.http.HttpClient，
	 * 401 异常被包装后 message 通常含 "401"/"Unauthorized"。天花板：若未来 SDK 改用其他异常类型且 message 不含关键字，需扩展
	 * instanceof 检查（如 WebClientResponseException.getStatusCode()==401）。
	 * </p>
	 */
	private static boolean isNeedsAuthException(Throwable e) {
		Throwable current = e;
		while (current != null) {
			String message = current.getMessage();
			if (message != null) {
				String lower = message.toLowerCase();
				if (lower.contains("401") || lower.contains("unauthorized")) {
					return true;
				}
			}
			current = current.getCause();
		}
		return false;
	}

	/**
	 * 从 MCP server 拉取工具列表并转换为 {@link McpToolInfo}（加前缀）。
	 */
	private List<McpToolInfo> fetchTools(McpSyncClient client, String serverName) {
		List<McpSchema.Tool> mcpTools = client.listTools().tools();
		List<McpToolInfo> result = new ArrayList<>(mcpTools.size());
		for (McpSchema.Tool tool : mcpTools) {
			result.add(new McpToolInfo(McpToolInfo.prefixedName(serverName, tool.name()), tool.name(),
					tool.description(), serverName));
		}
		return result;
	}

	/**
	 * 从 MCP server 读取 instructions 文本（initialize 响应中返回）。
	 * <p>
	 * 读取失败降级为 null（不影响连接成功状态）。server 未提供 instructions 时 {@code getServerInstructions()}
	 * 返回 null，本方法透传 null。
	 * </p>
	 * @param client 已初始化的 MCP 同步客户端
	 * @return instructions 文本（可 null）
	 */
	private String fetchInstructions(McpSyncClient client) {
		try {
			return client.getServerInstructions();
		}
		catch (Exception e) {
			// 部分旧版 server 可能不支持 instructions 读取，降级为 null
			log.warn("[MCP] 读取 server instructions 失败（降级为不注入）: {}", e.getMessage());
			return null;
		}
	}

	// ==================== McpRegistry：resources + instructions ====================

	@Override
	public List<McpResourceInfo> listResources(String serverName) {
		McpClientEntry entry = entries.get(serverName);
		if (entry == null || entry.client == null || entry.status.status() != McpConnectionStatus.CONNECTED) {
			return List.of();
		}
		try {
			// McpSyncClient.listResources() 内部调 Mono.block()，可能被 reactor-http-nio 线程调用。
			List<McpSchema.Resource> resources = McpBlockingGuard
				.callOnVirtualThread(() -> entry.client.listResources().resources());
			List<McpResourceInfo> result = new ArrayList<>(resources.size());
			for (McpSchema.Resource r : resources) {
				result
					.add(new McpResourceInfo(r.uri(), r.name(), r.title(), r.description(), r.mimeType(), serverName));
			}
			return result;
		}
		catch (Exception e) {
			log.warn("[MCP] listResources 失败: server={}, error={}", serverName, e.getMessage());
			return List.of();
		}
	}

	@Override
	public List<McpResourceTemplate> listResourceTemplates(String serverName) {
		McpClientEntry entry = entries.get(serverName);
		if (entry == null || entry.client == null || entry.status.status() != McpConnectionStatus.CONNECTED) {
			return List.of();
		}
		try {
			// McpSyncClient.listResourceTemplates() 内部调 Mono.block()，可能被 reactor-http-nio
			// 线程调用。
			List<McpSchema.ResourceTemplate> templates = McpBlockingGuard
				.callOnVirtualThread(() -> entry.client.listResourceTemplates().resourceTemplates());
			List<McpResourceTemplate> result = new ArrayList<>(templates.size());
			for (McpSchema.ResourceTemplate t : templates) {
				result.add(new McpResourceTemplate(t.uriTemplate(), t.name(), t.title(), t.description(), t.mimeType(),
						serverName));
			}
			return result;
		}
		catch (Exception e) {
			log.warn("[MCP] listResourceTemplates 失败: server={}, error={}", serverName, e.getMessage());
			return List.of();
		}
	}

	@Override
	public Optional<McpResourceContent> readResource(String serverName, String uri) {
		McpClientEntry entry = entries.get(serverName);
		if (entry == null || entry.client == null || entry.status.status() != McpConnectionStatus.CONNECTED) {
			return Optional.empty();
		}
		try {
			// McpSyncClient.readResource() 内部调 Mono.block()，可能被 reactor-http-nio 线程调用。
			McpSchema.ReadResourceResult result = McpBlockingGuard
				.callOnVirtualThread(() -> entry.client.readResource(new McpSchema.ReadResourceRequest(uri)));
			List<McpSchema.ResourceContents> contents = result.contents();
			if (contents == null || contents.isEmpty()) {
				return Optional.empty();
			}
			// MCP 协议规定 readResource 返回的 contents 列表中每项为 TextResourceContents 或
			// BlobResourceContents
			// 通常只返回一项（同名 URI 的内容）；若 server 返回多项，取第一项
			McpSchema.ResourceContents first = contents.get(0);
			String mimeType = first.mimeType();
			if (first instanceof McpSchema.TextResourceContents text) {
				return Optional.of(new McpResourceContent(text.uri(), mimeType, text.text(), null));
			}
			if (first instanceof McpSchema.BlobResourceContents blob) {
				return Optional.of(new McpResourceContent(blob.uri(), mimeType, null, blob.blob()));
			}
			// 未知子类型，降级为空文本
			return Optional.of(new McpResourceContent(first.uri(), mimeType, "", null));
		}
		catch (Exception e) {
			log.warn("[MCP] readResource 失败: server={}, uri={}, error={}", serverName, uri, e.getMessage());
			return Optional.empty();
		}
	}

	@Override
	public List<McpServerInstructions> instructions() {
		List<McpServerInstructions> result = new ArrayList<>();
		for (McpClientEntry entry : entries.values()) {
			if (entry == null || entry.status.status() != McpConnectionStatus.CONNECTED || entry.instructions == null) {
				continue;
			}
			List<String> toolNames = entry.tools.stream().map(McpToolInfo::name).toList();
			result.add(new McpServerInstructions(entry.config.name(), entry.instructions, toolNames));
		}
		return result.stream().sorted((a, b) -> a.serverName().compareToIgnoreCase(b.serverName())).toList();
	}

	@Override
	public List<McpResourceInfo> listSkillResources(String serverName) {
		// 过滤 listResources 结果中 uri 以 skill:// 开头的资源；listResources 已处理异常返回空列表
		return listResources(serverName).stream()
			.filter(r -> r.uri() != null && r.uri().startsWith(McpRegistry.SKILL_URI_SCHEME))
			.toList();
	}

	/**
	 * 发布 MCP 工具列表变更事件（供阶段 6 SSE 监听器刷新前端）。
	 */
	private void publishToolsChanged(String serverName) {
		eventPublisher.publishEvent(new McpToolsChanged(serverName, Instant.now()));
	}

	/** 获取指定 server 的当前状态（不存在时抛异常） */
	private McpServerStatus currentStatus(String name) {
		McpClientEntry entry = entries.get(name);
		if (entry == null) {
			throw new IllegalArgumentException("MCP server 不存在: " + name);
		}
		return entry.status;
	}

	/** 获取指定 server 的 per-name 锁（不存在时创建） */
	private ReentrantLock lockFor(String name) {
		return locks.computeIfAbsent(name, k -> new ReentrantLock());
	}

	/**
	 * 清除指定 server 的 needs-auth 缓存（OAuth 授权成功后调用）。
	 * <p>
	 * 清缓存后下次 {@link #connectInternal} 入口检查不再命中，可重新发起连接。由外部 OAuth 成功回调（如 controller 在
	 * token 持久化后）调用——{@code YuemoMcpClientManager} 内部无法感知 OAuth 授权完成时机，故提供此 public
	 * 方法供外部触发。
	 * </p>
	 * @param serverName server 名称（不存在的 server 为 noop，不抛异常）
	 */
	@Override
	public void clearNeedsAuthCache(String serverName) {
		needsAuthCache.remove(serverName);
	}

	/**
	 * 触发指定 server 的自动重连（异步启动 {@link ReconnectTask}）。
	 * <p>
	 * MCP SDK 2.0.0 的 {@link McpSyncClient} 无 onclose 回调 API，本方法作为 onclose 的主动触发入口，
	 * 供外部（如健康检查、onclose 替代逻辑、测试）调用。{@link #manualDisconnectFlags} 为 true 时直接返回 不启动重连（用户主动
	 * disconnect/remove/shutdown/reload 场景）。
	 * </p>
	 * @param serverName server 名称（不存在的 server 为 noop，不抛异常）
	 */
	void triggerReconnect(String serverName) {
		if (isManualDisconnect(serverName)) {
			log.debug("[MCP] triggerReconnect 被 manualDisconnect 拦截: server={}", serverName);
			return;
		}
		if (!entries.containsKey(serverName)) {
			// server 不存在，noop
			return;
		}
		Thread thread = new Thread(new ReconnectTask(serverName), "mcp-reconnect-" + serverName);
		thread.setDaemon(true);
		thread.start();
	}

	/** 判断指定 server 是否处于 manualDisconnect 状态（true=用户主动断开，拦截自动重连） */
	private boolean isManualDisconnect(String serverName) {
		return Boolean.TRUE.equals(manualDisconnectFlags.get(serverName));
	}

	/** 静默 sleep，不抛 InterruptedException（重连退避用） */
	private static void sleepQuietly(long ms) {
		try {
			Thread.sleep(ms);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * 自动重连任务：指数退避重试连接指定 server。
	 * <p>
	 * 退避序列：{@link #reconnectInitialBackoffMs} × 2^(attempt-1)，上限 {@link #MAX_BACKOFF_MS}。
	 * 默认 1s→2s→4s→8s→16s（共 5 次）。每次重连前 sleep 退避时间，然后调 {@link #connectInternal}：
	 * <ul>
	 * <li>成功（CONNECTED）→ 退出，{@link #publishToolsChanged} 已由 connectInternal 发布</li>
	 * <li>NEEDS_AUTH → 退出（需用户授权，避免对授权服务器反复打 401）</li>
	 * <li>FAILED → 继续下一次重试</li>
	 * </ul>
	 * 5 次均失败后置 FAILED 状态（error 含"自动重连"标识）并发布事件。
	 * </p>
	 */
	private class ReconnectTask implements Runnable {

		private final String serverName;

		ReconnectTask(String serverName) {
			this.serverName = serverName;
		}

		@Override
		public void run() {
			for (int attempt = 1; attempt <= MAX_RECONNECT_ATTEMPTS; attempt++) {
				// 重连前检查 manualDisconnect（用户可能在重连过程中主动断开）
				if (isManualDisconnect(serverName)) {
					log.info("[MCP] 自动重连被 manualDisconnect 拦截: server={}, attempt={}", serverName, attempt);
					return;
				}
				// 指数退避：initial × 2^(attempt-1)，上限 MAX_BACKOFF_MS
				long backoff = Math.min(reconnectInitialBackoffMs * (1L << (attempt - 1)), MAX_BACKOFF_MS);
				log.info("[MCP] 自动重连 attempt {}/{}: server={}, backoff={}ms", attempt, MAX_RECONNECT_ATTEMPTS,
						serverName, backoff);
				sleepQuietly(backoff);

				McpClientEntry entry = entries.get(serverName);
				if (entry == null) {
					// server 已被 remove，停止重连
					log.info("[MCP] 自动重连停止（server 已删除）: server={}", serverName);
					return;
				}
				try {
					connectInternal(entry.config);
				}
				catch (Exception e) {
					// connectInternal 内部已捕获异常置状态，此处兜底防止异常逃逸中断循环
					log.warn("[MCP] 自动重连 attempt {}/{} 异常: server={}, error={}", attempt, MAX_RECONNECT_ATTEMPTS,
							serverName, e.getMessage());
				}
				// 检查连接结果
				McpClientEntry after = entries.get(serverName);
				if (after == null) {
					return;
				}
				McpConnectionStatus statusAfter = after.status.status();
				if (statusAfter == McpConnectionStatus.CONNECTED) {
					log.info("[MCP] 自动重连成功: server={}, attempt={}", serverName, attempt);
					return;
				}
				if (statusAfter == McpConnectionStatus.NEEDS_AUTH) {
					// 401 需用户授权，停止重连（避免对授权服务器反复打 401）
					log.info("[MCP] 自动重连停止（NEEDS_AUTH，需用户授权）: server={}", serverName);
					return;
				}
				log.warn("[MCP] 自动重连 attempt {}/{} 失败: server={}, status={}", attempt, MAX_RECONNECT_ATTEMPTS,
						serverName, statusAfter);
			}
			// 5 次均失败，置 FAILED 并写"自动重连"错误信息
			McpClientEntry entry = entries.get(serverName);
			if (entry != null) {
				entries.put(serverName,
						new McpClientEntry(entry.config, null, new McpServerStatus(serverName,
								McpConnectionStatus.FAILED, "自动重连失败（" + MAX_RECONNECT_ATTEMPTS + " 次重试均失败）", 0),
								List.of(), null));
				publishToolsChanged(serverName);
				log.error("[MCP] 自动重连最终失败（{} 次重试均失败）: server={}", MAX_RECONNECT_ATTEMPTS, serverName);
			}
		}

	}

	/**
	 * 单个 server 的运行时条目（config + client + status + tools + instructions）。
	 * <p>
	 * 字段为 volatile：status/tools/instructions 在 connect/disconnect 时整体替换（不可变对象），
	 * 读线程拿到的快照要么是旧的要么是新的，不会看到半更新状态。
	 * </p>
	 */
	private static final class McpClientEntry {

		final McpServerConfig config;

		volatile McpSyncClient client;

		volatile McpServerStatus status;

		volatile List<McpToolInfo> tools;

		/** server 在 initialize 响应中返回的 instructions 文本（null 表示未提供，空串表示 server 显式返回空） */
		volatile String instructions;

		/** 便捷构造器（instructions=null，供 FAILED/NEEDS_AUTH 场景使用） */
		McpClientEntry(McpServerConfig config, McpSyncClient client, McpServerStatus status, List<McpToolInfo> tools) {
			this(config, client, status, tools, null);
		}

		McpClientEntry(McpServerConfig config, McpSyncClient client, McpServerStatus status, List<McpToolInfo> tools,
				String instructions) {
			this.config = config;
			this.client = client;
			this.status = status;
			this.tools = tools;
			this.instructions = instructions;
		}

	}

}
