package com.yuemo.ai.chat.infrastructure.ai.mcp;

import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpAuthToken;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpClientRegistration;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpOAuthConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.registry.McpAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpOAuthPort;
import com.yuemo.ai.chat.domain.port.registry.McpServerConfigPort;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/**
 * MCP OAuth 2.0 授权提供者：实现 {@link McpOAuthPort}，构建授权 URL + 交换 code 换 token + state CSRF 防护 +
 * access token 过期时用 refresh_token 换新 token。
 *
 * <p>
 * 实现 OAuth 2.0 授权码流程（RFC 6749 §4.1）与 refresh 流程（RFC 6749 §6）的核心逻辑，供
 * {@code McpApplicationService} 通过端口委派调用：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["buildAuthorizationUrl(serverName)"] --> B["serverConfigPort.getServer → McpServerConfig.Remote → oauth"]
 *     B --> C["生成 state + code_verifier + 存入 pendingStates（state → serverName + 过期时间 + code_verifier）"]
 *     C --> D["拼接 authorizationUrl?...&state=...&code_challenge=SHA256(verifier)&code_challenge_method=S256"]
 *     D --> E["返回 URL 给前端，前端打开浏览器"]
 *     E --> F["用户在浏览器授权"]
 *     F --> G["OAuth server 回调 GET /api/mcp/oauth/callback?code=xxx&state=xxx"]
 *     G --> H["exchangeCodeForToken(code, state)"]
 *     H --> I{"state 存在且未过期?"}
 *     I -- 否 --> J["抛 IllegalStateException（CSRF 攻击或 state 过期）"]
 *     I -- 是 --> K["用 state 反查 serverName + McpOAuthConfig + code_verifier"]
 *     K --> L["POST tokenUrl: grant_type=authorization_code&code=...&code_verifier=...(PKCE 回传)"]
 *     L --> M["解析 access_token/refresh_token/expires_in"]
 *     M --> N["authPort.saveToken(serverName, McpAuthToken)"]
 *     N --> O["返回 serverName"]
 *     P["refreshToken(serverName)"] --> Q["authPort.loadToken → 旧 McpAuthToken"]
 *     Q --> R{"refreshToken 字段非空?"}
 *     R -- 否 --> S["抛 IllegalStateException（无法 refresh）"]
 *     R -- 是 --> T["POST tokenUrl: grant_type=refresh_token&refresh_token=...&client_id=..."]
 *     T --> U{"响应 4xx?"}
 *     U -- 是 --> V["authPort.removeToken + 抛 RuntimeException（触发上层 NEEDS_AUTH）"]
 *     U -- 否 --> W["解析新 access_token/refresh_token/expires_in"]
 *     W --> X["authPort.saveToken（持久化新 token，可能含轮换的 refresh_token）"]
 *     X --> Y["返回新 McpAuthToken"]
 *     Z["registerClient(serverName)"] --> ZA{"clientId 已存在?"}
 *     ZA -- 是 --> ZB["抛 IllegalStateException（不应触发 DCR）"]
 *     ZA -- 否 --> ZC["GET authorizationServerMetadataUrl（RFC 8414 metadata 发现）"]
 *     ZC --> ZD{"metadata 含 registration_endpoint?"}
 *     ZD -- 否 --> ZE["抛 IllegalStateException（不支持 DCR）"]
 *     ZD -- 是 --> ZF["POST registration_endpoint：client_name/redirect_uris/grant_types/response_types"]
 *     ZF --> ZG["解析 client_id/client_secret/client_id_issued_at/client_secret_expires_at"]
 *     ZG --> ZH["构造新 McpOAuthConfig（覆盖 clientId/clientSecret） → configLoader.saveServer 回填 mcp.json"]
 *     ZH --> ZI["返回 McpClientRegistration"]
 * ```
 * @formatter:on
 *
 * <p>
 * state 管理：{@link #pendingStates} 为 in-memory 映射（state → {@link StateEntry}，含 serverName + 过期时间 +
 * PKCE code_verifier）， TTL 10 分钟。用 state 作为主键反查 serverName 与 code_verifier，因此 OAuth 回调 URL
 * 只需携带 code + state（符合 RFC 6749），不需要额外传递 serverName。state 一次性使用——校验通过后立即移除，防止重放攻击。
 * </p>
 * <p>
 * ponytail: 不持久化 state——应用重启后 pending state 失效，用户需重新发起授权。 可接受：OAuth 授权是交互式流程，
 * 用户不会在重启期间保持授权中间态。
 * </p>
 *
 * <p>
 * ponytail: token 交换/refresh 用 WebClient（项目已强制 Reactive 栈）。token 响应按 OAuth 2.0 标准
 * {@code application/json} 格式解析：{@code access_token}/{@code refresh_token}/{@code expires_in}/
 * {@code token_type}/{@code scope}。部分 OAuth server（如 GitHub）返回非标准字段，需在解析时容错。
 * </p>
 *
 * <p>
 * <b>refresh 失败语义</b>：refresh 请求返回 400/401 或抛异常时，本类负责清除该 server 的 token 缓存
 * （{@link McpAuthPort#removeToken}），并抛出 {@link RuntimeException} 给上层。上层（{@code YuemoMcpClientManager}
 * 的 {@code connectInternal}）捕获 401 异常后置 {@code NEEDS_AUTH} 状态并写 needs-auth 缓存，触发用户重新授权。
 * </p>
 *
 * <p>
 * <b>DCR（RFC 7591）</b>：{@link #registerClient(String)} 在 {@code clientId} 为空 且
 * {@code authorizationServerMetadataUrl} 非空时由 {@code McpClientFactory.createRemoteClient} 触发，
 * 完成 metadata 发现（RFC 8414）+ 客户端注册 + 凭证回填到 {@code mcp.json}。DCR 失败时抛
 * {@link RuntimeException}，由上层 {@code YuemoMcpClientManager.connectInternal} 捕获后置 FAILED 状态。
 * </p>
 */
@Slf4j
@Component
public class YuemoMcpOAuthProvider implements McpOAuthPort {

	/** OAuth 2.0 标准 response_type */
	private static final String RESPONSE_TYPE_CODE = "code";

	/** OAuth 2.0 标准 grant_type：授权码交换 */
	private static final String GRANT_TYPE_AUTHORIZATION_CODE = "authorization_code";

	/** OAuth 2.0 标准 grant_type：refresh token 换新 token（RFC 6749 §6） */
	private static final String GRANT_TYPE_REFRESH_TOKEN = "refresh_token";

	/** RFC 7591 DCR 注册请求：token 端点认证方式——public client（无 client_secret） */
	private static final String DCR_TOKEN_ENDPOINT_AUTH_METHOD_NONE = "none";

	/** RFC 8414 metadata 字段：DCR 注册端点 */
	private static final String METADATA_REGISTRATION_ENDPOINT = "registration_endpoint";

	/** RFC 7591 DCR 响应字段：client_id */
	private static final String DCR_RESPONSE_CLIENT_ID = "client_id";

	/** RFC 7591 DCR 响应字段：client_secret */
	private static final String DCR_RESPONSE_CLIENT_SECRET = "client_secret";

	/** RFC 7591 DCR 响应字段：client_id_issued_at（Unix 秒） */
	private static final String DCR_RESPONSE_CLIENT_ID_ISSUED_AT = "client_id_issued_at";

	/** RFC 7591 DCR 响应字段：client_secret_expires_at（Unix 秒，0 表示不过期） */
	private static final String DCR_RESPONSE_CLIENT_SECRET_EXPIRES_AT = "client_secret_expires_at";

	/** RFC 7591 DCR 响应字段：redirect_uris（数组） */
	private static final String DCR_RESPONSE_REDIRECT_URIS = "redirect_uris";

	/** RFC 7591 DCR 请求字段：client_name */
	private static final String DCR_REQUEST_CLIENT_NAME = "client_name";

	/** RFC 7591 DCR 请求字段：redirect_uris */
	private static final String DCR_REQUEST_REDIRECT_URIS = "redirect_uris";

	/** RFC 7591 DCR 请求字段：grant_types */
	private static final String DCR_REQUEST_GRANT_TYPES = "grant_types";

	/** RFC 7591 DCR 请求字段：response_types */
	private static final String DCR_REQUEST_RESPONSE_TYPES = "response_types";

	/** RFC 7591 DCR 请求字段：token_endpoint_auth_method */
	private static final String DCR_REQUEST_TOKEN_ENDPOINT_AUTH_METHOD = "token_endpoint_auth_method";

	/** RFC 7591 DCR 请求字段：scope */
	private static final String DCR_REQUEST_SCOPE = "scope";

	/** RFC 7591 §3.2.1：client_secret_expires_at=0 表示不过期 */
	private static final long DCR_SECRET_NEVER_EXPIRES = 0L;

	/** pending state 映射（state → StateEntry，含 serverName + 过期时间 + PKCE code_verifier） */
	private final Map<String, StateEntry> pendingStates = new ConcurrentHashMap<>();

	private final McpAuthPort authPort;

	/**
	 * MCP server 配置查询端口：用于查询 McpServerConfig.Remote 的 OAuth 配置（clientId/tokenUrl 等）。
	 * <p>
	 * 注入 {@link McpServerConfigPort}（由 {@code McpConfigLoader} 实现，读 mcp.json 磁盘 SSOT），
	 * 替代原先的 {@code McpRegistry} 依赖，切断 {@code YuemoMcpClientManager → McpClientFactory →
	 * McpOAuthPort → McpRegistry} 循环。
	 * </p>
	 */
	private final McpServerConfigPort serverConfigPort;

	private final WebClient webClient;

	/**
	 * MCP 配置加载器：用于 DCR 注册成功后回填 {@code clientId}/{@code clientSecret} 到 {@code mcp.json}。
	 * <p>
	 * 仅 {@link #registerClient(String)} 路径使用，refresh/token 交换路径不依赖。 注入 infrastructure 层
	 * {@link McpConfigLoader} 而非走端口—— {@code mcp.json} 持久化是 infrastructure 关注点， 不污染
	 * domain 端口 {@link McpRegistry}（查询端口只读）。
	 * </p>
	 */
	private final McpConfigLoader configLoader;

	/**
	 * 业务配置端口：用于读取 OAuth state TTL（mcp.oauth.stateTtlMinutes）。
	 * <p>
	 * mcp/oauth 段由 BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 */
	private final BusinessConfigPort businessConfigPort;

	public YuemoMcpOAuthProvider(McpAuthPort authPort, McpServerConfigPort serverConfigPort,
			BusinessConfigPort businessConfigPort, McpConfigLoader configLoader) {
		this.authPort = authPort;
		this.serverConfigPort = serverConfigPort;
		this.businessConfigPort = businessConfigPort;
		this.configLoader = configLoader;
		// 按 mcp.oauth.http.{connect,read}-timeout-seconds 构造带超时的 WebClient
		// 用 JDK 自带 HttpClient + Spring 7 的 JdkClientHttpConnector（零新依赖，infrastructure
		// 模块未引入
		// reactor-netty，故不用 ReactorClientHttpConnector）。
		// BusinessConfigHolder 启动时快速失败保证 mcp.oauth.http() 非 null（与 resolveStateTtl 同源）
		var http = businessConfigPort.current().mcp().oauth().http();
		HttpClient jdkClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(http.connectTimeoutSeconds()))
			.build();
		JdkClientHttpConnector connector = new JdkClientHttpConnector(jdkClient);
		connector.setReadTimeout(Duration.ofSeconds(http.readTimeoutSeconds()));
		this.webClient = WebClient.builder().clientConnector(connector).build();
	}

	/**
	 * 解析 state TTL。
	 * <p>
	 * 从 {@code BusinessConfigPort.current().mcp().oauth().stateTtlMinutes()} 读取， 由
	 * BusinessConfigHolder 启动时快速失败保证非 null。
	 * </p>
	 */
	private Duration resolveStateTtl() {
		return Duration.ofMinutes(businessConfigPort.current().mcp().oauth().stateTtlMinutes());
	}

	@Override
	public String buildAuthorizationUrl(String serverName) {
		McpOAuthConfig config = resolveOAuthConfig(serverName);
		return buildAuthorizationUrl(serverName, config);
	}

	@Override
	public String exchangeCodeForToken(String code, String state) {
		// 用 state 反查 serverName + 校验过期
		StateEntry entry = pendingStates.remove(state);
		if (entry == null) {
			throw new IllegalStateException("OAuth state 不存在或已被使用: state=" + state);
		}
		if (Instant.now().isAfter(entry.expiresAt())) {
			throw new IllegalStateException("OAuth state 已过期（超过 " + resolveStateTtl().toMinutes() + " 分钟）");
		}
		String serverName = entry.serverName();
		McpOAuthConfig config = resolveOAuthConfig(serverName);
		exchangeCodeForToken(serverName, config, code, state, entry.codeVerifier());
		return serverName;
	}

	@Override
	public McpAuthToken refreshToken(String serverName) {
		// 1. 读旧 token
		McpAuthToken oldToken = authPort.loadToken(serverName)
			.orElseThrow(() -> new IllegalStateException(
					"OAuth refresh 失败：server [" + serverName + "] 无已保存的 token，需先完成授权码流程"));

		// 2. 校验 refreshToken 字段非空（信任边界处的输入校验）
		if (oldToken.refreshToken() == null || oldToken.refreshToken().isBlank()) {
			throw new IllegalStateException(
					"OAuth refresh 失败：server [" + serverName + "] 的 token 无 refresh_token 字段，需重新授权");
		}

		McpOAuthConfig config = resolveOAuthConfig(serverName);
		log.info("[MCP-OAUTH] 开始 refresh token: server={}", serverName);

		// 3. 向 tokenUrl 发 grant_type=refresh_token 请求
		Map<String, Object> tokenResponse;
		try {
			tokenResponse = postRefreshTokenRequest(config, oldToken.refreshToken());
		}
		catch (WebClientResponseException e) {
			// 4xx/5xx 响应：清缓存 + 抛异常（触发上层 NEEDS_AUTH）
			clearTokenAndThrow(serverName,
					"OAuth refresh 失败（HTTP " + e.getStatusCode().value() + "）: " + e.getResponseBodyAsString(), e);
			// clearTokenAndThrow 一定抛出，此处返回仅为编译器满意
			throw new IllegalStateException("unreachable");
		}
		catch (Exception e) {
			// 网络异常等：清缓存 + 抛异常
			clearTokenAndThrow(serverName, "OAuth refresh 失败（网络异常）: " + e.getMessage(), e);
			throw new IllegalStateException("unreachable");
		}

		if (tokenResponse == null) {
			clearTokenAndThrow(serverName, "OAuth refresh 失败：响应为空", null);
			throw new IllegalStateException("unreachable");
		}

		// 4. 解析新 token（refresh_token 字段可能为空——某些 OAuth server 不轮换 refresh_token，
		// 此时复用旧 refresh_token）
		McpAuthToken newToken = parseRefreshResponse(tokenResponse, oldToken.refreshToken());
		authPort.saveToken(serverName, newToken);
		log.info("[MCP-OAUTH] token refresh 成功: server={}, tokenType={}, scope={}, refreshRotated={}", serverName,
				newToken.tokenType(), newToken.scope(), !newToken.refreshToken().equals(oldToken.refreshToken()));
		return newToken;
	}

	/**
	 * 发起 {@code grant_type=refresh_token} 请求。
	 * <p>
	 * 请求体（RFC 6749 §6）：{@code grant_type=refresh_token} + {@code refresh_token} +
	 * {@code client_id} （public client 必须） + {@code client_secret}（confidential client
	 * 必须，为空时仍发送空串以兼容某些 严格校验的 server）。 不携带 {@code redirect_uri}——refresh 流程不涉及回调。
	 * </p>
	 * @param config OAuth 配置（取 tokenUrl/clientId/clientSecret/scope）
	 * @param refreshToken 旧 refresh_token
	 * @return token 端点响应（{@code application/json}，含 access_token/expires_in 等字段）
	 */
	@SuppressWarnings("unchecked")
	private Map<String, Object> postRefreshTokenRequest(McpOAuthConfig config, String refreshToken) {
		BodyInserters.FormInserter<String> form = BodyInserters.fromFormData("grant_type", GRANT_TYPE_REFRESH_TOKEN)
			.with("refresh_token", refreshToken)
			.with("client_id", config.clientId())
			// client_secret 可为 null（public client），发送空串以兼容严格校验的 server
			.with("client_secret", config.clientSecret() != null ? config.clientSecret() : "");
		// scope 可选：RFC 6749 §6 建议 refresh 时不指定 scope（默认与原 token 一致），故不主动追加
		return webClient.post()
			.uri(config.tokenUrl())
			.header("Accept", "application/json")
			.header("Content-Type", "application/x-www-form-urlencoded")
			.body(form)
			.retrieve()
			.bodyToMono(Map.class)
			.block();
	}

	/**
	 * 清除 token 缓存并抛出异常。
	 * <p>
	 * refresh 失败时调用：先 {@link McpAuthPort#removeToken} 清除旧 token（避免下次 refresh 用到已失效的
	 * refresh_token），再抛 {@link RuntimeException}
	 * 给上层。上层（{@code YuemoMcpClientManager.connectInternal}） 捕获 401/Unauthorized 异常后置
	 * {@code NEEDS_AUTH} 状态，触发用户重新授权。
	 * </p>
	 * @param serverName server 名称
	 * @param message 异常 message（含原因描述）
	 * @param cause 原始异常（可为 null）
	 */
	private void clearTokenAndThrow(String serverName, String message, Throwable cause) {
		try {
			authPort.removeToken(serverName);
			log.warn("[MCP-OAUTH] refresh 失败已清除 token 缓存: server={}, message={}", serverName, message);
		}
		catch (Exception removeError) {
			log.warn("[MCP-OAUTH] 清除 token 缓存失败（忽略）: server={}, error={}", serverName, removeError.getMessage());
		}
		if (cause != null) {
			throw new RuntimeException(message, cause);
		}
		throw new RuntimeException(message);
	}

	/**
	 * 解析 refresh token 响应。
	 * <p>
	 * 字段规则（RFC 6749 §5.1）：{@code access_token}/{@code expires_in}/{@code token_type} 必有；
	 * {@code refresh_token} 可选（仅在 OAuth server 轮换 refresh_token 时返回，不返回则复用旧
	 * refresh_token）； {@code scope} 可选。
	 * </p>
	 * @param response token 端点响应
	 * @param oldRefreshToken 旧 refresh_token（响应未返回新 refresh_token 时复用）
	 */
	private McpAuthToken parseRefreshResponse(Map<String, Object> response, String oldRefreshToken) {
		String accessToken = (String) response.get("access_token");
		// refresh_token 可选：OAuth server 不轮换时不返回，复用旧 refresh_token
		String refreshToken = (String) response.get("refresh_token");
		if (refreshToken == null || refreshToken.isBlank()) {
			refreshToken = oldRefreshToken;
		}
		String tokenType = (String) response.get("token_type");
		if (tokenType == null) {
			tokenType = "Bearer";
		}
		String scope = (String) response.get("scope");

		Instant expiresAt = null;
		Object expiresInObj = response.get("expires_in");
		if (expiresInObj instanceof Number num) {
			expiresAt = Instant.now().plusSeconds(num.longValue());
		}

		if (accessToken == null || accessToken.isBlank()) {
			throw new RuntimeException("OAuth refresh 失败：响应中无 access_token");
		}

		return new McpAuthToken(accessToken, refreshToken, expiresAt, tokenType, scope);
	}

	@Override
	public McpClientRegistration registerClient(String serverName) {
		McpOAuthConfig config = resolveOAuthConfig(serverName);
		String metadataUrl = config.authorizationServerMetadataUrl();
		// 信任边界处的输入校验：未声明 metadata URL 直接抛 IllegalStateException（不可恢复的配置错误，
		// 区别于 HTTP 失败的 RuntimeException）
		if (metadataUrl == null || metadataUrl.isBlank()) {
			throw new IllegalStateException(
					"OAuth DCR 失败：server [" + serverName + "] 未声明 authorizationServerMetadataUrl");
		}

		log.info("[MCP-OAUTH] 开始 DCR: server={}, metadataUrl={}", serverName, metadataUrl);

		// 1. RFC 8414 metadata 发现：GET authorizationServerMetadataUrl
		Map<String, Object> metadata = fetchServerMetadata(metadataUrl);

		// 2. 从 metadata 中提取 registration_endpoint；不存在 → 抛 IllegalStateException
		String registrationEndpoint = extractRegistrationEndpoint(metadata, metadataUrl);

		// 3. RFC 7591 注册：POST registration_endpoint 提交 client metadata
		McpClientRegistration registration = registerAtEndpoint(registrationEndpoint, serverName, config);
		log.info("[MCP-OAUTH] DCR 成功: server={}, clientId={}, clientIdIssuedAt={}, secretExpiresAt={}", serverName,
				registration.clientId(), registration.clientIdIssuedAt(), registration.clientSecretExpiresAt());

		// 4. 回填 clientId/clientSecret 到 mcp.json（DCR 的副作用：持久化）
		persistRegistration(serverName, config, registration);

		return registration;
	}

	/**
	 * GET 授权服务器 metadata URL（RFC 8414）。
	 * @param metadataUrl metadata 发现端点
	 * @return metadata JSON 解析后的键值映射
	 * @throws RuntimeException HTTP 4xx/5xx 或网络异常时抛出
	 */
	@SuppressWarnings("unchecked")
	private Map<String, Object> fetchServerMetadata(String metadataUrl) {
		try {
			return webClient.get()
				.uri(metadataUrl)
				.header("Accept", "application/json")
				.retrieve()
				.bodyToMono(Map.class)
				.block();
		}
		catch (WebClientResponseException e) {
			throw new RuntimeException("DCR metadata 发现失败（HTTP " + e.getStatusCode().value() + "）: "
					+ e.getResponseBodyAsString() + ", url=" + metadataUrl, e);
		}
		catch (Exception e) {
			throw new RuntimeException("DCR metadata 发现失败（网络异常）: url=" + metadataUrl + ", error=" + e.getMessage(), e);
		}
	}

	/**
	 * 从 metadata 中提取 {@code registration_endpoint}。
	 * @param metadata RFC 8414 metadata 响应
	 * @param metadataUrl metadata URL（仅用于异常描述）
	 * @throws IllegalStateException metadata 为空或不含 {@code registration_endpoint}
	 * 时抛出（授权服务器不支持 DCR）
	 */
	private String extractRegistrationEndpoint(Map<String, Object> metadata, String metadataUrl) {
		if (metadata == null) {
			throw new IllegalStateException("授权服务器 metadata 响应为空: " + metadataUrl);
		}
		Object endpoint = metadata.get(METADATA_REGISTRATION_ENDPOINT);
		if (endpoint == null || endpoint.toString().isBlank()) {
			throw new IllegalStateException("授权服务器不支持 DCR（metadata 中无 registration_endpoint）: " + metadataUrl);
		}
		return endpoint.toString();
	}

	/**
	 * POST 到 registration_endpoint 注册客户端（RFC 7591）。
	 * <p>
	 * 请求体按 RFC 7591 §2 构造：{@code client_name}/{@code redirect_uris}/{@code grant_types}/
	 * {@code response_types}/{@code token_endpoint_auth_method}/{@code scope}。
	 * </p>
	 * <p>
	 * ponytail: {@code token_endpoint_auth_method} 用 {@code none}（public client）， 与 PKCE
	 * 配合形成 native app 安全模型——MCP 客户端无 server 端保存 secret 的能力， 强制 confidential client 模式会让
	 * secret 暴露在 {@code mcp.json} 明文中。天花板：未来支持 confidential client 时可由
	 * {@code McpOAuthConfig} 新增字段控制。
	 * </p>
	 * @param registrationEndpoint DCR 注册端点 URL
	 * @param serverName server 名称（用于 client_name）
	 * @param config OAuth 配置（取 redirectUri/scope）
	 * @return 新注册的客户端凭证
	 * @throws RuntimeException HTTP 4xx/5xx 或网络异常时抛出
	 */
	@SuppressWarnings("unchecked")
	private McpClientRegistration registerAtEndpoint(String registrationEndpoint, String serverName,
			McpOAuthConfig config) {
		Map<String, Object> requestBody = buildDcrRequestBody(serverName, config);
		Map<String, Object> response;
		try {
			response = webClient.post()
				.uri(registrationEndpoint)
				.header("Accept", "application/json")
				.header("Content-Type", "application/json")
				.body(BodyInserters.fromValue(requestBody))
				.retrieve()
				.bodyToMono(Map.class)
				.block();
		}
		catch (WebClientResponseException e) {
			throw new RuntimeException("DCR 注册失败（HTTP " + e.getStatusCode().value() + "）: "
					+ e.getResponseBodyAsString() + ", url=" + registrationEndpoint, e);
		}
		catch (Exception e) {
			throw new RuntimeException("DCR 注册失败（网络异常）: url=" + registrationEndpoint + ", error=" + e.getMessage(), e);
		}
		if (response == null) {
			throw new RuntimeException("DCR 注册失败：响应为空, url=" + registrationEndpoint);
		}
		return parseRegistrationResponse(response);
	}

	/**
	 * 构造 RFC 7591 §2 DCR 注册请求体。
	 * <p>
	 * 字段含义：
	 * </p>
	 * <ul>
	 * <li>{@code client_name}——固定前缀 {@code yuemo-mcp-}，便于用户在 OAuth server 控制台识别</li>
	 * <li>{@code redirect_uris}——使用 {@link McpOAuthConfig#redirectUri()}（应用回调端点）</li>
	 * <li>{@code grant_types}——同时声明 authorization_code 与 refresh_token，支持后续 refresh
	 * 流程</li>
	 * <li>{@code response_types}——{@code code}（授权码模式）</li>
	 * <li>{@code token_endpoint_auth_method}——{@code none}（public client + PKCE，无
	 * secret）</li>
	 * <li>{@code scope}——透传配置的 scope（可为 null）</li>
	 * </ul>
	 */
	private Map<String, Object> buildDcrRequestBody(String serverName, McpOAuthConfig config) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put(DCR_REQUEST_CLIENT_NAME, "yuemo-mcp-" + serverName);
		// redirect_uris 是数组（RFC 7591 §2），redirectUri 必非空（resolveOAuthConfig 后续
		// validateOAuthConfig 保证）
		body.put(DCR_REQUEST_REDIRECT_URIS, List.of(config.redirectUri()));
		// 同时声明 authorization_code 与 refresh_token，让注册的 client 后续可走 refresh 流程
		body.put(DCR_REQUEST_GRANT_TYPES, List.of(GRANT_TYPE_AUTHORIZATION_CODE, GRANT_TYPE_REFRESH_TOKEN));
		body.put(DCR_REQUEST_RESPONSE_TYPES, List.of(RESPONSE_TYPE_CODE));
		body.put(DCR_REQUEST_TOKEN_ENDPOINT_AUTH_METHOD, DCR_TOKEN_ENDPOINT_AUTH_METHOD_NONE);
		if (config.scope() != null && !config.scope().isBlank()) {
			body.put(DCR_REQUEST_SCOPE, config.scope());
		}
		return body;
	}

	/**
	 * 解析 RFC 7591 §3.2.1 DCR 注册响应。
	 * <p>
	 * 字段规则：
	 * </p>
	 * <ul>
	 * <li>{@code client_id}（必需）——缺失时抛 RuntimeException</li>
	 * <li>{@code client_secret}（可选）——public client
	 * 不返回，{@code token_endpoint_auth_method=none} 时通常为 null</li>
	 * <li>{@code client_id_issued_at}/{@code client_secret_expires_at}（可选，Unix 秒）——0
	 * 表示不过期</li>
	 * <li>{@code redirect_uris}（可选，数组）——注册服务器回显/裁剪后的回调 URI</li>
	 * </ul>
	 */
	private McpClientRegistration parseRegistrationResponse(Map<String, Object> response) {
		String clientId = (String) response.get(DCR_RESPONSE_CLIENT_ID);
		if (clientId == null || clientId.isBlank()) {
			throw new RuntimeException("DCR 注册失败：响应中无 client_id");
		}
		String clientSecret = (String) response.get(DCR_RESPONSE_CLIENT_SECRET);

		Instant clientIdIssuedAt = parseUnixSeconds(response.get(DCR_RESPONSE_CLIENT_ID_ISSUED_AT));
		Instant clientSecretExpiresAt = parseUnixSeconds(response.get(DCR_RESPONSE_CLIENT_SECRET_EXPIRES_AT));

		List<String> redirectUris = parseStringList(response.get(DCR_RESPONSE_REDIRECT_URIS));

		return new McpClientRegistration(clientId, clientSecret, clientIdIssuedAt, clientSecretExpiresAt, redirectUris);
	}

	/**
	 * 解析 RFC 7591 时间戳字段（Unix 秒）。
	 * @return {@link Instant}；值为 0（不过期）或非数字时返回 null
	 */
	private static Instant parseUnixSeconds(Object value) {
		if (value instanceof Number num) {
			long seconds = num.longValue();
			// RFC 7591 §3.2.1：client_secret_expires_at=0 表示不过期——用 null 表示
			return seconds == DCR_SECRET_NEVER_EXPIRES ? null : Instant.ofEpochSecond(seconds);
		}
		return null;
	}

	/** 解析字符串数组字段，非 String 元素被过滤。 */
	private static List<String> parseStringList(Object value) {
		if (value instanceof List<?> list) {
			return list.stream().filter(obj -> obj instanceof String).map(obj -> (String) obj).toList();
		}
		return List.of();
	}

	/**
	 * 回填 DCR 凭证到 {@code mcp.json}。
	 * <p>
	 * 策略：从 {@link #serverConfigPort} 重新加载 server 配置（避免与
	 * {@link #resolveOAuthConfig(String)} 拿到的旧引用混淆），构造新的 {@link McpOAuthConfig}（覆盖
	 * {@code clientId}/{@code clientSecret}，保留其他字段），再构造新的
	 * {@link McpServerConfig.Remote}（保留 url/headers/enabled/timeout） 通过
	 * {@link McpConfigLoader#saveServer} 全量覆盖写。
	 * </p>
	 * <p>
	 * <b>失败语义</b>：回填失败仅记录 WARN 日志，不抛异常——DCR 已成功，调用方拿到内存中的凭证可继续创建 client； mcp.json
	 * 未持久化意味着下次连接会重新触发 DCR（OAuth server 通常会幂等返回相同 clientId， 或返回新的也无所谓）。
	 * </p>
	 * @param serverName server 名称
	 * @param oldConfig 旧 OAuth 配置（取 redirectUri/scope 等保留字段）
	 * @param registration DCR 注册响应
	 */
	private void persistRegistration(String serverName, McpOAuthConfig oldConfig, McpClientRegistration registration) {
		McpServerConfig serverConfig = serverConfigPort.getServer(serverName)
			.orElseThrow(() -> new IllegalStateException("DCR 回填失败：server 不存在: " + serverName));
		if (!(serverConfig instanceof McpServerConfig.Remote remote)) {
			throw new IllegalStateException("DCR 回填失败：server 非 remote 类型: " + serverName);
		}
		McpOAuthConfig newOauth = new McpOAuthConfig(registration.clientId(),
				// clientSecret 为 null 时保留旧值（旧值通常也是 null，但防御性保留以兼容配置漂移场景）
				registration.clientSecret() != null ? registration.clientSecret() : oldConfig.clientSecret(),
				oldConfig.scope(), oldConfig.redirectUri(), oldConfig.authorizationUrl(), oldConfig.tokenUrl(),
				oldConfig.authorizationServerMetadataUrl());
		McpServerConfig.Remote newRemote = new McpServerConfig.Remote(remote.name(), remote.url(), remote.headers(),
				newOauth, remote.enabled(), remote.timeout());
		try {
			configLoader.saveServer(newRemote);
			log.info("[MCP-OAUTH] DCR 凭证已回填到 mcp.json: server={}, clientId={}", serverName, registration.clientId());
		}
		catch (Exception e) {
			// 回填失败不阻断 DCR——内存中的 registration 仍可用，下次连接会重新 DCR
			log.warn("[MCP-OAUTH] DCR 凭证回填 mcp.json 失败（DCR 仍返回内存中的凭证）: server={}, error={}", serverName,
					e.getMessage());
		}
	}

	/**
	 * 构建 OAuth 2.0 授权 URL（含 state CSRF 防护）。
	 * @param serverName server 名称（用于 state 关联）
	 * @param config OAuth 配置
	 * @return 完整授权 URL（前端用 window.open 或 shell.openExternal 打开浏览器）
	 * @throws IllegalArgumentException OAuth 配置缺失 authorizationUrl/clientId/redirectUri
	 * 时抛出
	 */
	private String buildAuthorizationUrl(String serverName, McpOAuthConfig config) {
		validateOAuthConfig(config);

		String state = UUID.randomUUID().toString().replace("-", "");
		String codeVerifier = PkceUtil.generateCodeVerifier();
		pendingStates.put(state, new StateEntry(serverName, Instant.now().plus(resolveStateTtl()), codeVerifier));
		log.info("[MCP-OAUTH] 生成授权 URL: server={}, state={}", serverName, state);

		StringBuilder url = new StringBuilder(config.authorizationUrl());
		url.append(url.indexOf("?") >= 0 ? "&" : "?");
		url.append("response_type=").append(RESPONSE_TYPE_CODE);
		url.append("&client_id=").append(encode(config.clientId()));
		url.append("&redirect_uri=").append(encode(config.redirectUri()));
		if (config.scope() != null && !config.scope().isBlank()) {
			url.append("&scope=").append(encode(config.scope()));
		}
		url.append("&state=").append(state);
		// PKCE（RFC 7636）：code_challenge = BASE64URL(SHA256(code_verifier))，method=S256
		url.append("&code_challenge=").append(encode(PkceUtil.computeCodeChallenge(codeVerifier)));
		url.append("&code_challenge_method=").append(PkceUtil.CHALLENGE_METHOD_S256);
		return url.toString();
	}

	/**
	 * 用授权码交换 token 并持久化。
	 * @param serverName server 名称（已通过 state 反查获得）
	 * @param config OAuth 配置
	 * @param code OAuth server 回调返回的授权码
	 * @param state OAuth server 回调返回的 state（已在
	 * {@link #exchangeCodeForToken(String, String)} 中校验）
	 */
	@SuppressWarnings("unchecked")
	private void exchangeCodeForToken(String serverName, McpOAuthConfig config, String code, String state,
			String codeVerifier) {
		validateOAuthConfig(config);

		log.info("[MCP-OAUTH] 开始交换 token: server={}, state={}", serverName, state);

		Map<String, Object> tokenResponse;
		try {
			tokenResponse = webClient.post()
				.uri(config.tokenUrl())
				.header("Accept", "application/json")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.body(BodyInserters.fromFormData("grant_type", GRANT_TYPE_AUTHORIZATION_CODE)
					.with("code", code)
					.with("redirect_uri", config.redirectUri())
					.with("client_id", config.clientId())
					.with("client_secret", config.clientSecret() != null ? config.clientSecret() : "")
					// PKCE（RFC 7636）：回传 code_verifier，OAuth server 校验
					// SHA256(verifier)==challenge
					.with("code_verifier", codeVerifier))
				.retrieve()
				.bodyToMono(Map.class)
				.block();
		}
		catch (WebClientResponseException e) {
			// token 交换失败：尚未保存任何 token，无需清缓存（区别于 refreshToken 路径的 clearTokenAndThrow）
			throw new RuntimeException("OAuth token 交换失败（HTTP " + e.getStatusCode().value() + "）: "
					+ e.getResponseBodyAsString() + ", server=" + serverName, e);
		}
		catch (Exception e) {
			throw new RuntimeException("OAuth token 交换失败（网络异常）: server=" + serverName + ", error=" + e.getMessage(), e);
		}

		if (tokenResponse == null) {
			throw new RuntimeException("OAuth token 交换失败：响应为空");
		}

		McpAuthToken token = parseTokenResponse(tokenResponse);
		authPort.saveToken(serverName, token);
		log.info("[MCP-OAUTH] token 交换成功: server={}, tokenType={}, scope={}", serverName, token.tokenType(),
				token.scope());
	}

	/**
	 * 从 {@link McpServerConfigPort} 查询 server 配置并提取 OAuth 配置。
	 * @throws IllegalArgumentException server 不存在、非 remote 类型、或 oauth 配置缺失时抛出
	 */
	private McpOAuthConfig resolveOAuthConfig(String serverName) {
		McpServerConfig serverConfig = serverConfigPort.getServer(serverName)
			.orElseThrow(() -> new IllegalArgumentException("MCP server 不存在: " + serverName));
		if (!(serverConfig instanceof McpServerConfig.Remote remote)) {
			throw new IllegalArgumentException("MCP server [" + serverName + "] 非 remote 类型，不支持 OAuth");
		}
		McpOAuthConfig oauth = remote.oauth();
		if (oauth == null) {
			throw new IllegalArgumentException("MCP server [" + serverName + "] 未配置 oauth");
		}
		return oauth;
	}

	/**
	 * 解析 OAuth 2.0 标准 token 响应。
	 * <p>
	 * 标准字段：{@code access_token}/{@code refresh_token}/{@code expires_in}/{@code token_type}/
	 * {@code scope}。{@code expires_in} 为秒数，转为 {@link Instant} 过期时间。
	 * </p>
	 */
	private McpAuthToken parseTokenResponse(Map<String, Object> response) {
		String accessToken = (String) response.get("access_token");
		String refreshToken = (String) response.get("refresh_token");
		String tokenType = (String) response.get("token_type");
		if (tokenType == null) {
			tokenType = "Bearer";
		}
		String scope = (String) response.get("scope");

		Instant expiresAt = null;
		Object expiresInObj = response.get("expires_in");
		if (expiresInObj instanceof Number num) {
			expiresAt = Instant.now().plusSeconds(num.longValue());
		}

		if (accessToken == null || accessToken.isBlank()) {
			throw new RuntimeException("OAuth token 交换失败：响应中无 access_token");
		}

		return new McpAuthToken(accessToken, refreshToken, expiresAt, tokenType, scope);
	}

	/** 校验 OAuth 配置完整性 */
	private static void validateOAuthConfig(McpOAuthConfig config) {
		if (config == null) {
			throw new IllegalArgumentException("OAuth 配置为空");
		}
		if (config.authorizationUrl() == null || config.authorizationUrl().isBlank()) {
			throw new IllegalArgumentException("OAuth authorizationUrl 不能为空");
		}
		if (config.tokenUrl() == null || config.tokenUrl().isBlank()) {
			throw new IllegalArgumentException("OAuth tokenUrl 不能为空");
		}
		if (config.clientId() == null || config.clientId().isBlank()) {
			throw new IllegalArgumentException("OAuth clientId 不能为空");
		}
		if (config.redirectUri() == null || config.redirectUri().isBlank()) {
			throw new IllegalArgumentException("OAuth redirectUri 不能为空");
		}
	}

	/** URL 编码（UTF-8） */
	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	/**
	 * pending state 条目（serverName + 过期时间 + PKCE code_verifier）。
	 *
	 * @param serverName 关联的 server 名称（用于 state 反查）
	 * @param expiresAt 过期时间（创建时刻 + {@link #resolveStateTtl()}）
	 * @param codeVerifier PKCE code_verifier（RFC 7636，授权时生成 challenge，token 交换时回传
	 * verifier）
	 */
	private record StateEntry(String serverName, Instant expiresAt, String codeVerifier) {
	}

}
