package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpAuthToken;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpClientRegistration;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpOAuthConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpOAuthPort;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * MCP 客户端工厂：按 {@link McpServerConfig} 创建并初始化 {@link McpSyncClient}。
 *
 * <p>
 * 封装 MCP Java SDK 的 transport 构造 + client builder + initialize 流程， 屏蔽底层 API 细节。
 * {@link YuemoMcpClientManager} 通过本工厂创建 client，捕获异常后设置 FAILED 状态。
 * </p>
 *
 * <p>
 * 创建流程（stdio）：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["create(Local config)"] --> B["resolveWindowsCommand(command)"]
 *     B --> C["ServerParameters.builder(executable).args(...).env(...).build()"]
 *     C --> D["new YuemoStdioClientTransport(params, mapper, cwd)"]
 *     D --> E["McpClient.sync(transport).clientInfo(...).requestTimeout(...).initializationTimeout(...).build()"]
 *     E --> F["client.initialize()"]
 *     F --> G["返回 McpSyncClient"]
 * ```
 * @formatter:on
 *
 * <p>
 * 创建流程（remote）：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["create(Remote config)"] --> B["parseUrl → baseUri + endpointPath"]
 *     B --> C{"endpointPath 含 /sse?"}
 *     C -- 是 --> D["createSseTransport(baseUri, endpointPath)"]
 *     C -- 否 --> E["createStreamableHttpTransport(baseUri, endpointPath 或 /mcp)"]
 *     E --> F{"initialize 成功?"}
 *     F -- 成功 --> G["返回 McpSyncClient"]
 *     F -- 失败 --> H["createSseTransport(baseUri, /sse) 降级"]
 *     D --> I["McpClient.sync(transport).clientInfo(...).requestTimeout(...).initializationTimeout(...).build()"]
 *     H --> I
 *     I --> J["client.initialize()"]
 *     J --> G
 * ```
 * @formatter:on
 *
 * <p>
 * Windows 兼容：{@code npx}/{@code npm}/{@code node} 等 Node.js 工具链在 Windows 下是 {@code .cmd}
 * 批处理文件。 经实测，{@code cmd.exe /c npx} 包装会吞掉 stdin 导致 server 收不到 initialize
 * 请求（卡死到 initializationTimeout）； 而 {@code ProcessBuilder} 在 Windows 上可直接执行
 * {@code .cmd} 文件（{@code CreateProcess} 识别扩展名）。 因此策略改为：对已知 Node.js 工具链命令追加
 * {@code .cmd} 后缀，绕过 {@code cmd.exe} 中间层。
 * </p>
 *
 * <p>
 * ponytail: MCP SDK 的 {@code ServerParameters.builder} 未提供 cwd 方法，故通过自定义
 * {@link YuemoStdioClientTransport} 重写 {@code getProcessBuilder()} 设置 {@code ProcessBuilder.directory}。
 * 天花板：若未来 MCP SDK 原生支持 cwd，可去掉自定义 transport 直接使用官方 API。
 * </p>
 */
@Slf4j
@Component
public class McpClientFactory {

	/** MCP 客户端标识名称（出现在 server 端的连接日志中） */
	private static final String CLIENT_NAME = "yuemo-mcp-client";

	/** MCP 客户端版本号 */
	private static final String CLIENT_VERSION = "1.0.0";

	/** StreamableHTTP 默认 endpoint 路径（URL 未指定路径时用此值） */
	private static final String DEFAULT_HTTP_ENDPOINT = "/mcp";

	/** SSE 降级 endpoint 路径（StreamableHTTP 失败后尝试此 SSE 路径） */
	private static final String FALLBACK_SSE_ENDPOINT = "/sse";

	/** stdio 进程关闭：SIGINT 发送后等待退出的时长（毫秒），对齐 claude-code */
	private static final long SIGINT_WAIT_MS = 100L;

	/** stdio 进程关闭：SIGTERM 发送后等待退出的时长（毫秒），对齐 claude-code */
	private static final long SIGTERM_WAIT_MS = 400L;

	/** stdio 进程关闭：各信号发送后轮询进程是否退出的最大等待（毫秒） */
	private static final long PROCESS_POLL_TIMEOUT_MS = 50L;

	/**
	 * 业务配置端口（每次 create 实时读取 MCP 全局参数生效值，支持运行时 PATCH 热更新）。
	 * <p>
	 * 注入 {@link BusinessConfigPort}（由 {@code BusinessConfigHolder} 实现）， 通过
	 * {@code port.current().mcp()} 取
	 * {@code defaultInitTimeoutMs}/{@code defaultTimeoutMs} 当前生效值。
	 * </p>
	 */
	private final BusinessConfigPort configPort;

	/** OAuth 凭证存储端口（remote server 连接时读取 token 注入 Authorization 头） */
	private final McpAuthPort authPort;

	/**
	 * OAuth 授权端口（access token 过期时调 {@link McpOAuthPort#refreshToken} 换新 token，避免用户重新授权）。
	 * <p>
	 * 仅在 remote server 已保存 OAuth token 且 {@link McpAuthToken#isExpired()} 返回 true 且
	 * refreshToken 字段非空时调用；refresh 失败时由 customizer 静默吞异常让旧 token 继续注入， 由后续 401 触发上层
	 * {@code YuemoMcpClientManager} 的 NEEDS_AUTH 流程。
	 * </p>
	 */
	private final McpOAuthPort oauthPort;

	public McpClientFactory(BusinessConfigPort configPort, McpAuthPort authPort, McpOAuthPort oauthPort) {
		this.configPort = configPort;
		this.authPort = authPort;
		this.oauthPort = oauthPort;
	}

	/**
	 * 按 server 配置创建并初始化 {@link McpSyncClient}。
	 * <p>
	 * 调用方负责捕获异常并设置 FAILED 状态；本方法成功返回即表示 transport 建立成功 + initialize 完成 （但尚未拉取工具列表，由
	 * {@link YuemoMcpClientManager} 调用 {@code listTools()}）。
	 * </p>
	 * @param config server 配置（local/remote）
	 * @return 已 initialize 的 McpSyncClient（调用方负责 close）
	 * @throws RuntimeException 连接/初始化失败时抛出（由调用方捕获）
	 */
	public McpSyncClient create(McpServerConfig config) {
		return switch (config) {
			case McpServerConfig.Local local -> createStdioClient(local);
			case McpServerConfig.Remote remote -> createRemoteClient(remote);
		};
	}

	/**
	 * 创建 stdio 类型的 MCP 客户端（本地子进程）。
	 * <p>
	 * 若配置了 {@code cwd}，通过 {@link YuemoStdioClientTransport} 将子进程工作目录设置为该路径， 否则沿用 Java
	 * 进程的工作目录（SDK 默认行为）。
	 * </p>
	 */
	private McpSyncClient createStdioClient(McpServerConfig.Local config) {
		List<String> resolved = resolveWindowsCommand(config.command());
		String executable = resolved.getFirst();
		List<String> args = resolved.size() > 1 ? new ArrayList<>(resolved.subList(1, resolved.size())) : List.of();

		Path cwd = config.cwd() != null && !config.cwd().isBlank() ? Path.of(config.cwd()).toAbsolutePath() : null;

		log.info("[MCP] 创建 stdio client: name={}, executable={}, args={}, env={}, cwd={}", config.name(), executable,
				args, config.environment().keySet(), cwd);

		ServerParameters params = ServerParameters.builder(executable).args(args).env(config.environment()).build();

		StdioClientTransport transport = new YuemoStdioClientTransport(params, McpJsonDefaults.getMapper(), cwd);

		return buildAndInitialize(transport, config.name(), resolveTimeout(config.timeout()));
	}

	/**
	 * 创建 remote 类型的 MCP 客户端（SSE/StreamableHTTP）。
	 * <p>
	 * 策略（对齐 opencode）：
	 * </p>
	 * <ol>
	 * <li>若 {@code oauth.clientId} 为空且声明了 {@code authorizationServerMetadataUrl}，先触发 DCR
	 * （{@link McpOAuthPort#registerClient}）拿 {@code clientId}/{@code clientSecret} 回填到内存
	 * config</li>
	 * <li>解析 URL 为 baseUri + endpointPath</li>
	 * <li>若 endpointPath 含 {@code /sse}，直接用 SSE transport</li>
	 * <li>否则优先 StreamableHTTP，失败则降级到 SSE（{@code /sse}）</li>
	 * </ol>
	 * <p>
	 * headers 通过 {@link McpSyncHttpClientRequestCustomizer} 透传到每个 HTTP 请求； 若该 server
	 * 已保存有效 OAuth token，同时注入 {@code Authorization: Bearer <token>} 头。
	 * </p>
	 * <p>
	 * <b>DCR 失败语义</b>：{@link McpOAuthPort#registerClient} 抛异常时本方法不捕获，直接传播给调用方
	 * （{@code YuemoMcpClientManager.connectInternal}），由上层捕获后置 FAILED 状态。spec Task 10 要求
	 * "失败时抛异常，由上层捕获置 FAILED 状态"——不在本方法内吞异常。
	 * </p>
	 */
	private McpSyncClient createRemoteClient(McpServerConfig.Remote config) {
		// DCR：未配置 clientId 且声明了 authorizationServerMetadataUrl 时先动态注册
		config = maybeRegisterClient(config);

		UrlParts parts = parseUrl(config.url());
		log.info("[MCP] 创建 remote client: name={}, baseUri={}, endpointPath={}", config.name(), parts.baseUri,
				parts.endpointPath);

		McpSyncHttpClientRequestCustomizer headerCustomizer = buildHeaderCustomizer(config.name(), config.headers());

		// URL 路径含 /sse 时直接走 SSE
		if (isSseEndpoint(parts.endpointPath)) {
			McpClientTransport transport = createSseTransport(parts.baseUri, parts.endpointPath, headerCustomizer);
			return buildAndInitialize(transport, config.name(), resolveTimeout(config.timeout()));
		}

		// 优先 StreamableHTTP
		String httpEndpoint = parts.endpointPath.isEmpty() ? DEFAULT_HTTP_ENDPOINT : parts.endpointPath;
		try {
			McpClientTransport transport = createStreamableHttpTransport(parts.baseUri, httpEndpoint, headerCustomizer);
			return buildAndInitialize(transport, config.name(), resolveTimeout(config.timeout()));
		}
		catch (Exception httpError) {
			log.warn("[MCP] StreamableHTTP 连接失败，降级到 SSE: name={}, endpoint={}, error={}", config.name(), httpEndpoint,
					httpError.getMessage());
			McpClientTransport transport = createSseTransport(parts.baseUri, FALLBACK_SSE_ENDPOINT, headerCustomizer);
			try {
				return buildAndInitialize(transport, config.name(), resolveTimeout(config.timeout()));
			}
			catch (Exception sseError) {
				// 两次都失败，抛聚合异常
				throw new RuntimeException("MCP 远程连接失败（StreamableHTTP 与 SSE 均失败）: name=" + config.name()
						+ ", httpError=" + httpError.getMessage() + ", sseError=" + sseError.getMessage(), sseError);
			}
		}
	}

	/**
	 * 构造 StreamableHTTP transport。
	 */
	private McpClientTransport createStreamableHttpTransport(String baseUri, String endpoint,
			McpSyncHttpClientRequestCustomizer headerCustomizer) {
		return HttpClientStreamableHttpTransport.builder(baseUri)
			.endpoint(endpoint)
			.httpRequestCustomizer(headerCustomizer)
			.build();
	}

	/**
	 * 构造 SSE transport。
	 */
	private McpClientTransport createSseTransport(String baseUri, String sseEndpoint,
			McpSyncHttpClientRequestCustomizer headerCustomizer) {
		return HttpClientSseClientTransport.builder(baseUri)
			.sseEndpoint(sseEndpoint)
			.httpRequestCustomizer(headerCustomizer)
			.build();
	}

	/**
	 * DCR 触发判定：未配置 {@code clientId} 且声明了 {@code authorizationServerMetadataUrl} 时调
	 * {@link McpOAuthPort#registerClient(String)} 注册客户端， 用返回的
	 * {@link McpClientRegistration} 构造新的 {@link McpOAuthConfig} +
	 * {@link McpServerConfig.Remote} 继续创建 client。
	 * <p>
	 * 触发条件（同时满足）：
	 * </p>
	 * <ul>
	 * <li>{@code oauth} 非空（remote server 配了 OAuth 段）</li>
	 * <li>{@code oauth.clientId} 为 null 或空白</li>
	 * <li>{@code oauth.authorizationServerMetadataUrl} 非空（声明支持 DCR）</li>
	 * </ul>
	 * <p>
	 * 任一条件不满足时原样返回 config（包括 oauth 已配置 clientId、或 oauth 为空，或 oauth 未声明
	 * metadataUrl——后者表示用户显式不希望走 DCR，由 buildAuthorizationUrl 抛 IllegalArgumentException
	 * 提示）。
	 * </p>
	 * @param config 原 remote server 配置
	 * @return DCR 成功后构造的新 Remote（含 clientId/clientSecret）；不需要 DCR 时原样返回
	 * @throws RuntimeException DCR 失败时抛出（由 {@code createRemoteClient} 直接传播给上层）
	 */
	private McpServerConfig.Remote maybeRegisterClient(McpServerConfig.Remote config) {
		McpOAuthConfig oauth = config.oauth();
		if (oauth == null) {
			return config;
		}
		boolean hasClientId = oauth.clientId() != null && !oauth.clientId().isBlank();
		boolean hasMetadataUrl = oauth.authorizationServerMetadataUrl() != null
				&& !oauth.authorizationServerMetadataUrl().isBlank();
		if (hasClientId || !hasMetadataUrl) {
			return config;
		}
		log.info("[MCP] 检测到 OAuth clientId 缺失，触发 DCR: server={}", config.name());
		McpClientRegistration registration = oauthPort.registerClient(config.name());
		McpOAuthConfig newOauth = new McpOAuthConfig(registration.clientId(),
				registration.clientSecret() != null ? registration.clientSecret() : oauth.clientSecret(), oauth.scope(),
				oauth.redirectUri(), oauth.authorizationUrl(), oauth.tokenUrl(),
				oauth.authorizationServerMetadataUrl());
		return new McpServerConfig.Remote(config.name(), config.url(), config.headers(), newOauth, config.enabled(),
				config.timeout());
	}

	/**
	 * 构造请求头 customizer：把 {@code config.headers()} 注入到每个 HTTP 请求； 若该 server 已保存 OAuth
	 * token，同时注入 {@code Authorization: Bearer <token>} 头。
	 * <p>
	 * <b>token 过期检测与 refresh</b>：每次请求时从 {@link McpAuthPort} 重新读取 token（避免使用创建 client
	 * 时的陈旧引用），若 {@link McpAuthToken#isExpired()} 返回 true 且 {@code refreshToken} 非空，调
	 * {@link McpOAuthPort#refreshToken(String)} 换新 token 后注入。refresh 失败时静默吞异常并使用旧 token
	 * 继续请求——后续 401 会触发上层 {@code YuemoMcpClientManager} 的 NEEDS_AUTH 流程，由用户重新授权。
	 * </p>
	 * <p>
	 * ponytail: 每次请求都 loadToken 带来一次本地文件 IO（{@code mcp-auth.json}），但 MCP 请求频率远低于文件 IO
	 * 开销，可接受。天花板：高 QPS 场景可改为 client 级 token 引用 + refresh 后回调更新，但当前 MCP 用例 不需要。
	 * </p>
	 */
	private McpSyncHttpClientRequestCustomizer buildHeaderCustomizer(String serverName, Map<String, String> headers) {
		boolean hasHeaders = headers != null && !headers.isEmpty();

		// 创建时一次性探测 token 是否存在：若完全无 token 且无自定义 headers，返回 noop customizer 避免空遍历。
		// 注意：后续每次请求时仍会重新 loadToken 以感知 refresh 后的新 token（OAuth 授权成功后需重建 client
		// 才能让 customizer 拿到 token，但同一 client 生命周期内的 refresh 由 lambda 内部处理）。
		// 此变量仅用于"是否有任意 token"的判定，不参与后续请求的 token 注入（lambda 内部重新 loadToken）。
		McpAuthToken anyTokenPresent = authPort.loadToken(serverName).orElse(null);
		if (!hasHeaders && anyTokenPresent == null) {
			return (rb, method, uri, body, ctx) -> {
			};
		}

		return (requestBuilder, method, uri, body, ctx) -> {
			if (hasHeaders) {
				for (var entry : headers.entrySet()) {
					requestBuilder.header(entry.getKey(), entry.getValue());
				}
			}
			// 每次请求时重新读 token（可能已被其他线程 refresh）
			McpAuthToken token = authPort.loadToken(serverName).orElse(null);
			if (token == null) {
				return;
			}
			// token 过期 + refreshToken 非空 → 尝试 refresh；失败时用旧 token 让 401 自然触发上层 NEEDS_AUTH
			if (token.isExpired() && token.refreshToken() != null && !token.refreshToken().isBlank()) {
				try {
					token = oauthPort.refreshToken(serverName);
				}
				catch (Exception e) {
					log.warn("[MCP] OAuth token refresh 失败，使用旧 token 继续请求（让 401 触发上层 NEEDS_AUTH）: server={}, error={}",
							serverName, e.getMessage());
					// token 保持为旧的引用（已 expired 但 accessToken 仍可能被 server 接受或返回 401）
				}
			}
			if (token.accessToken() != null && !token.accessToken().isBlank()) {
				requestBuilder.header("Authorization", "Bearer " + token.accessToken());
			}
		};
	}

	/**
	 * 解析 URL 为 baseUri + endpointPath。
	 * <p>
	 * 如 {@code https://example.com/mcp} → baseUri={@code https://example.com},
	 * endpointPath={@code /mcp}； {@code https://example.com} →
	 * baseUri={@code https://example.com}, endpointPath={@code ""}（空，用默认）。
	 * </p>
	 */
	private static UrlParts parseUrl(String url) {
		URI uri = URI.create(url);
		String baseUri = uri.getScheme() + "://" + uri.getRawAuthority();
		String path = uri.getRawPath();
		if (path == null || path.isEmpty() || path.equals("/")) {
			path = "";
		}
		return new UrlParts(baseUri, path);
	}

	/** 判断 endpointPath 是否为 SSE 路径（含 {@code /sse} 片段） */
	private static boolean isSseEndpoint(String endpointPath) {
		return endpointPath.endsWith("/sse") || endpointPath.contains("/sse/");
	}

	/**
	 * 用 transport 构造 McpSyncClient 并 initialize。
	 * @param transport 已构造的 transport（stdio/SSE/StreamableHTTP）
	 * @param serverName server 名称（用于 clientInfo 标识）
	 * @param timeoutMs 请求超时（毫秒）
	 * @return 已 initialize 的 McpSyncClient
	 */
	private McpSyncClient buildAndInitialize(McpClientTransport transport, String serverName, long timeoutMs) {
		McpSyncClient client = McpClient.sync(transport)
			.clientInfo(McpSchema.Implementation.builder(CLIENT_NAME, CLIENT_VERSION).title(serverName).build())
			.requestTimeout(Duration.ofMillis(timeoutMs))
			.initializationTimeout(Duration.ofMillis(configPort.current().mcp().defaultInitTimeoutMs()))
			.build();
		client.initialize();
		log.info("[MCP] client 初始化成功: serverName={}", serverName);
		return client;
	}

	/** 解析请求超时：server 配置优先，否则用全局默认 */
	private long resolveTimeout(Integer serverTimeout) {
		return serverTimeout != null ? serverTimeout : configPort.current().mcp().defaultTimeoutMs();
	}

	/**
	 * 优雅关闭 {@link McpSyncClient}：stdio 子进程走 SIGINT→SIGTERM→SIGKILL 三级策略，其余 transport 降级为
	 * {@link McpSyncClient#closeGracefully()}。
	 *
	 * <p>
	 * <b>实现动机</b>：{@link StdioClientTransport#closeGracefully()} 内部仅调用
	 * {@code Process.destroy()}（Unix=SIGTERM / Windows=TerminateProcess）， 缺少 SIGINT 软终止机会，导致
	 * MCP server 无法清理资源（如临时文件、子进程）。本方法补齐三级策略，对齐 claude-code 行为。
	 * </p>
	 *
	 * <p>
	 * <b>反射取 pid</b>：MCP SDK 2.0.0 的 {@link StdioClientTransport} 持有 {@code private Process process}
	 * 字段且无公开 getter，反射路径为：
	 * </p>
	 * @formatter:off
	 * ```mermaid
	 * flowchart LR
	 *     A["McpSyncClient"] -->|反射 delegate 字段| B["McpAsyncClient"]
	 *     B -->|反射 transport 字段| C["McpClientTransport"]
	 *     C -->|instanceof StdioClientTransport| D["反射 process 字段"]
	 *     D --> E["Process.pid()"]
	 * ```
	 * @formatter:on
	 * <p>
	 * ponytail: 反射访问 private 字段是脆弱的——MCP SDK 升级若重命名字段会破坏此逻辑。 反射失败时降级为
	 * {@code client.closeGracefully()}（SDK 默认行为，无 SIGINT 软终止）。 天花板：未来 SDK 若暴露 pid
	 * getter 或 onclose 回调，应改用官方 API。
	 * </p>
	 *
	 * <p>
	 * <b>跨平台策略</b>：
	 * </p>
	 * <ul>
	 * <li>Unix：{@code kill -INT pid}（100ms）→ {@code kill -TERM pid}（400ms）→ {@code kill -KILL pid}</li>
	 * <li>Windows：{@code taskkill /pid pid /T /F}（一次性递归终止进程树；Windows 无信号概念，不分级）</li>
	 * </ul>
	 * @param client 待关闭的 client（非 null）
	 * @param serverName server 名称（仅用于日志）
	 */
	public void closeGracefully(McpSyncClient client, String serverName) {
		if (client == null) {
			return;
		}
		Long pid = extractStdioPid(client);
		if (pid == null) {
			// 非 stdio transport 或反射失败，降级为 SDK 默认 closeGracefully
			log.debug("[MCP] 非 stdio transport 或反射取 pid 失败，降级为 SDK closeGracefully: server={}", serverName);
			invokeSdkClose(client, serverName);
			return;
		}
		if (SystemUtils.isWindows()) {
			closeWindowsProcessTree(pid, serverName);
			invokeSdkClose(client, serverName);
			return;
		}
		closeUnixProcessThreeStage(pid, serverName);
		invokeSdkClose(client, serverName);
	}

	/**
	 * 反射从 {@link McpSyncClient} 中提取 stdio 子进程 pid。
	 * <p>
	 * 路径：{@code McpSyncClient.delegate} → {@code McpAsyncClient.transport} →
	 * {@code StdioClientTransport.process} → {@code Process.pid()}。
	 * </p>
	 * @return pid（stdio transport 且进程已启动时）；否则返回 null（非 stdio 或反射失败）
	 */
	private Long extractStdioPid(McpSyncClient client) {
		try {
			Field delegateField = McpSyncClient.class.getDeclaredField("delegate");
			delegateField.setAccessible(true);
			McpAsyncClient asyncClient = (McpAsyncClient) delegateField.get(client);
			if (asyncClient == null) {
				// mock 对象或未初始化的 client，delegate 字段为 null
				return null;
			}

			Field transportField = McpAsyncClient.class.getDeclaredField("transport");
			transportField.setAccessible(true);
			Object transport = transportField.get(asyncClient);

			if (!(transport instanceof StdioClientTransport stdioTransport)) {
				return null;
			}
			Field processField = StdioClientTransport.class.getDeclaredField("process");
			processField.setAccessible(true);
			Process process = (Process) processField.get(stdioTransport);
			if (process == null) {
				return null;
			}
			return process.pid();
		}
		catch (NoSuchFieldException | IllegalAccessException | ClassCastException e) {
			log.warn("[MCP] 反射取 stdio pid 失败，降级为 SDK closeGracefully: error={}", e.getMessage());
			return null;
		}
	}

	/**
	 * Unix 平台三级信号关闭：SIGINT（100ms）→ SIGTERM（400ms）→ SIGKILL。
	 * <p>
	 * 每级发送信号后等待指定时长，检查进程是否已退出；已退出则跳过后续信号。
	 * </p>
	 */
	private void closeUnixProcessThreeStage(long pid, String serverName) {
		// 第一级：SIGINT（软终止，允许 MCP server 清理资源）
		sendUnixSignal(pid, "INT", serverName);
		if (isProcessExited(pid)) {
			log.debug("[MCP] SIGINT 后进程已退出: server={}, pid={}", serverName, pid);
			return;
		}
		sleepQuietly(SIGINT_WAIT_MS);

		// 第二级：SIGTERM（请求终止，SDK 默认行为）
		sendUnixSignal(pid, "TERM", serverName);
		if (isProcessExited(pid)) {
			log.debug("[MCP] SIGTERM 后进程已退出: server={}, pid={}", serverName, pid);
			return;
		}
		sleepQuietly(SIGTERM_WAIT_MS);

		// 第三级：SIGKILL（强制终止，不可阻塞）
		sendUnixSignal(pid, "KILL", serverName);
		log.debug("[MCP] 已发送 SIGKILL: server={}, pid={}", serverName, pid);
	}

	/**
	 * Windows 平台递归终止进程树。
	 * <p>
	 * Windows 无 POSIX 信号概念，{@code taskkill /pid <pid> /T /F} 一次性递归终止进程树（含子进程）。 {@code /F}
	 * 强制终止（等价 SIGKILL），因为 Windows 不支持 SIGINT/SIGTERM 软终止语义。
	 * </p>
	 * <p>
	 * ponytail: spec 提到 {@code taskkill /pid <pid> /T}（不含 /F），但实测不加 /F 时 taskkill
	 * 会尝试"优雅关闭" （发送 WM_CLOSE 消息），对无窗口的 console 子进程无效会卡住。 故加 /F 强制终止，与 Unix SIGKILL 对齐。
	 * </p>
	 */
	private void closeWindowsProcessTree(long pid, String serverName) {
		try {
			ProcessBuilder pb = new ProcessBuilder("taskkill", "/pid", String.valueOf(pid), "/T", "/F");
			pb.redirectErrorStream(true);
			Process taskkill = pb.start();
			boolean finished = taskkill.waitFor(SIGTERM_WAIT_MS + SIGINT_WAIT_MS, TimeUnit.MILLISECONDS);
			if (!finished) {
				taskkill.destroyForcibly();
				log.warn("[MCP] taskkill 超时未退出，已强制终止 taskkill 进程: server={}, pid={}", serverName, pid);
			}
			log.debug("[MCP] taskkill 完成: server={}, pid={}", serverName, pid);
		}
		catch (Exception e) {
			log.warn("[MCP] taskkill 执行失败: server={}, pid={}, error={}", serverName, pid, e.getMessage());
		}
	}

	/** Unix 平台发送信号：{@code kill -<signal> <pid>} */
	private void sendUnixSignal(long pid, String signal, String serverName) {
		try {
			ProcessBuilder pb = new ProcessBuilder("kill", "-" + signal, String.valueOf(pid));
			pb.redirectErrorStream(true);
			Process kill = pb.start();
			boolean finished = kill.waitFor(PROCESS_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
			if (!finished) {
				kill.destroyForcibly();
			}
		}
		catch (Exception e) {
			log.warn("[MCP] 发送 SIG{} 失败: server={}, pid={}, error={}", signal, serverName, pid, e.getMessage());
		}
	}

	/**
	 * 检查 Unix 进程是否已退出。
	 * <p>
	 * 通过 {@code kill -0 pid} 探测：返回 0 表示进程存活，非 0 表示已退出。
	 * </p>
	 */
	private boolean isProcessExited(long pid) {
		try {
			ProcessBuilder pb = new ProcessBuilder("kill", "-0", String.valueOf(pid));
			pb.redirectErrorStream(true);
			Process probe = pb.start();
			boolean finished = probe.waitFor(PROCESS_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
			return finished && probe.exitValue() != 0;
		}
		catch (Exception e) {
			// ponytail: 探测失败（如 kill 命令不存在、waitFor 被中断、权限不足）时返回 true 是保守策略——
			// 假定进程已退出，跳过后续 SIGTERM/SIGKILL，避免在 closeGracefully 中卡死。
			// 天花板：若进程实际仍存活（如 PATH 中无 kill、权限不足无法发信号），后续信号被跳过，
			// 进程可能成孤儿。升级路径：① 区分 IOException vs InterruptedException 给不同信号； ② 探测失败时
			// 仍发送 SIGKILL 兜底；③ 在 closeGracefully 调用方记录未退出 pid 供外部监控清理。
			return true;
		}
	}

	/** 调用 SDK 的 closeGracefully 并兜底 close（吞异常） */
	private void invokeSdkClose(McpSyncClient client, String serverName) {
		try {
			if (!client.closeGracefully()) {
				client.close();
			}
		}
		catch (Exception e) {
			log.warn("[MCP] SDK closeGracefully 异常（已忽略）: server={}, error={}", serverName, e.getMessage());
		}
	}

	/** 静默 sleep，不抛 InterruptedException（关闭路径不阻塞业务） */
	private static void sleepQuietly(long ms) {
		try {
			Thread.sleep(ms);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Windows 下对已知 Node.js 工具链命令（npx/npm/node/pnpm/yarn）追加 {@code .cmd} 后缀。
	 * <p>
	 * 经实测，{@code cmd.exe /c npx} 包装会吞掉 stdin 导致 server 收不到 initialize 请求（卡死到
	 * initializationTimeout）。 而 {@code ProcessBuilder} 在 Windows 上可直接执行 {@code .cmd}
	 * 文件（{@code CreateProcess} 识别扩展名），因此改为追加后缀绕过 {@code cmd.exe} 中间层。
	 * </p>
	 * <p>
	 * 已含扩展名（{@code .exe}/{@code .cmd}/{@code .bat}）或非 Windows 平台的命令原样返回。
	 * </p>
	 * <p>
	 * ponytail: 只处理已知 Node.js 工具链命令，覆盖 99% 的 MCP server 场景。 其他自定义命令（如
	 * {@code python}/{@code uvx}）若在 Windows 下是 {@code .cmd}，需用户在 mcp.json 中显式写
	 * {@code python.cmd}（天花板：未枚举的命令需用户手动加后缀）。
	 * </p>
	 */
	private static List<String> resolveWindowsCommand(List<String> command) {
		if (!SystemUtils.isWindows()) {
			return command;
		}
		String first = command.getFirst();
		String lower = first.toLowerCase();
		// 已含扩展名或本身就是 cmd.exe，原样返回
		if (lower.endsWith(".exe") || lower.endsWith(".cmd") || lower.endsWith(".bat") || lower.contains("cmd")) {
			return command;
		}
		// 已知 Node.js 工具链命令追加 .cmd 后缀
		if (isNodeToolchainCommand(lower)) {
			List<String> resolved = new ArrayList<>(command);
			resolved.set(0, first + ".cmd");
			return resolved;
		}
		return command;
	}

	/** 判断是否为已知 Node.js 工具链命令（Windows 下为 .cmd 批处理）。 */
	private static boolean isNodeToolchainCommand(String lower) {
		return lower.equals("npx") || lower.equals("npm") || lower.equals("node") || lower.equals("pnpm")
				|| lower.equals("yarn") || lower.equals("npx-cli") || lower.equals("npm-cli");
	}

	/** URL 解析结果（baseUri + endpointPath） */
	private record UrlParts(String baseUri, String endpointPath) {
	}

	/**
	 * 支持工作目录（cwd）的 stdio transport。
	 * <p>
	 * MCP SDK 的 {@code ServerParameters.builder} 未提供 cwd 方法，而 stdio 子进程默认继承 Java 进程的
	 * 工作目录，导致相对路径产物（如 Playwright MCP 的 {@code .playwright-mcp/page-*.yml} 快照）落在错误目录。
	 * 本类重写受保护的 {@link #getProcessBuilder()}，在 {@code cwd} 非空时设置
	 * {@code ProcessBuilder.directory}，使子进程以指定工作目录启动。
	 * </p>
	 * <p>
	 * {@code cwd} 为 null 时完全退化为 SDK 默认行为（不调 directory，保持字节码级等价）。
	 * </p>
	 */
	private static final class YuemoStdioClientTransport extends StdioClientTransport {

		/** 子进程工作目录（null 表示沿用 Java 进程 cwd） */
		private final Path cwd;

		private YuemoStdioClientTransport(ServerParameters params, McpJsonMapper jsonMapper, Path cwd) {
			super(params, jsonMapper);
			this.cwd = cwd;
		}

		@Override
		protected ProcessBuilder getProcessBuilder() {
			ProcessBuilder processBuilder = super.getProcessBuilder();
			if (cwd != null) {
				processBuilder.directory(cwd.toFile());
			}
			return processBuilder;
		}

	}

}
