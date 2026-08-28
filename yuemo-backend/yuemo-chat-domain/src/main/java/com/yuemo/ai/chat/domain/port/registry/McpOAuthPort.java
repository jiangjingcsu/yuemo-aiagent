package com.yuemo.ai.chat.domain.port.registry;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpAuthToken;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpClientRegistration;

/**
 * MCP OAuth 2.0 授权端口（driven port）。
 *
 * <p>
 * 定义 MCP server OAuth 授权码流程的契约：构建授权 URL + 交换 code 换 token + state CSRF 防护 + access token
 * 过期时用 refresh_token 换新 token。 由 infrastructure 层 {@code YuemoMcpOAuthProvider}
 * 实现，application 层 {@code McpApplicationService} 通过本端口委派 OAuth 操作，避免直接依赖 infrastructure
 * 层。
 * </p>
 *
 * <p>
 * 实现类负责从 {@link McpRegistry} 查询 server 配置并提取 {@code McpOAuthConfig}， 调用方只需传入
 * serverName（构建授权 URL 时）或 state（回调时），无需关心配置查询与类型判断。
 * </p>
 *
 * <p>
 * state 与 serverName 的关联：{@code buildAuthorizationUrl} 生成 state 时在内部建立
 * {@code state → serverName} 映射，{@code exchangeCodeForToken} 用 state 反查 serverName， 因此
 * OAuth 回调 URL 只需携带 code + state（符合 RFC 6749），不需要额外传递 serverName。
 * </p>
 *
 * <p>
 * 端口方法不依赖任何 Spring AI / MCP SDK 类型，仅使用 domain 层值对象， 确保领域层不被框架污染。
 * </p>
 */
public interface McpOAuthPort {

	/**
	 * 构建 OAuth 2.0 授权 URL（含 state CSRF 防护）。
	 * @param serverName server 名称（需为 remote + oauth 配置完整）
	 * @return 完整授权 URL（前端用 shell.openExternal 打开浏览器）
	 * @throws IllegalArgumentException server 不存在、非 remote 类型、或 oauth 配置缺失时抛出
	 */
	String buildAuthorizationUrl(String serverName);

	/**
	 * 用授权码交换 token 并持久化。
	 * <p>
	 * 通过 state 反查 serverName（无需调用方传入），完成 token 交换后持久化到 {@link McpAuthPort}。 state
	 * 一次性消费——校验通过后 立即移除，防止重放攻击，因此无需额外提供 clearPendingState 方法。
	 * </p>
	 * @param code OAuth server 回调返回的授权码
	 * @param state CSRF 防护 state（需与 {@link #buildAuthorizationUrl} 生成的一致）
	 * @return 关联的 server 名称（供 controller 重定向到正确页面）
	 * @throws IllegalStateException state 不匹配或已过期时抛出（CSRF 防护）
	 * @throws RuntimeException token 交换失败时抛出
	 */
	String exchangeCodeForToken(String code, String state);

	/**
	 * 用 refresh_token 换取新的 access token 并持久化（RFC 6749 §6）。
	 * <p>
	 * access token 过期时由 {@code McpClientFactory.buildHeaderCustomizer} 检测后调用本方法，避免用户重新
	 * 走授权码流程。新 token（含可能轮换的 refresh_token）持久化到 {@link McpAuthPort}。
	 * </p>
	 * <p>
	 * <b>失败语义</b>：refresh 请求返回 400/401 或抛异常时，实现类负责清除该 server 的 token 缓存
	 * （{@link McpAuthPort#removeToken}），并抛出异常给上层。上层（{@code YuemoMcpClientManager}）捕获后 置
	 * NEEDS_AUTH 状态，触发用户重新授权流程。
	 * </p>
	 * @param serverName server 名称
	 * @return 新的 {@link McpAuthToken}（已持久化到 {@link McpAuthPort}）
	 * @throws IllegalStateException 旧 token 不存在或 refreshToken 字段为空时抛出（无法 refresh）
	 * @throws RuntimeException refresh 请求失败（含 400/401 响应）时抛出（已清除 token 缓存）
	 */
	McpAuthToken refreshToken(String serverName);

	/**
	 * 通过 RFC 7591 动态客户端注册（DCR）注册新客户端并回填到 {@code mcp.json}。
	 * <p>
	 * 触发条件：{@code McpOAuthConfig.clientId} 为空 且
	 * {@code McpOAuthConfig.authorizationServerMetadataUrl} 非空。 由
	 * {@code McpClientFactory.createRemoteClient} 在创建 remote client 之前检测后调用， 拿到返回的
	 * {@link McpClientRegistration} 后用其 {@code clientId}/{@code clientSecret} 构造新的
	 * {@code McpOAuthConfig} 继续 OAuth 流程。
	 * </p>
	 * <p>
	 * 实现流程（RFC 8414 + RFC 7591）：
	 * </p>
	 * <ol>
	 * <li>GET {@code authorizationServerMetadataUrl} 拿授权服务器 metadata（RFC 8414）</li>
	 * <li>从 metadata 中找 {@code registration_endpoint} 字段；不存在则抛
	 * {@link IllegalStateException}（授权服务器不支持 DCR）</li>
	 * <li>POST 到 {@code registration_endpoint} 注册客户端（按 RFC 7591 格式提交
	 * {@code client_name}/{@code redirect_uris}/{@code grant_types}/{@code response_types}/
	 * {@code token_endpoint_auth_method}）</li>
	 * <li>解析响应拿 {@code client_id}/{@code client_secret}</li>
	 * <li>回填到 {@code mcp.json}（构造新 {@code McpOAuthConfig} 后由持久化层覆盖写）</li>
	 * </ol>
	 * <p>
	 * <b>持久化职责</b>：本方法负责将新 {@code clientId}/{@code clientSecret} 持久化到
	 * {@code mcp.json}，确保下次连接时无需重新注册。调用方仅需用返回的 {@link McpClientRegistration} 构造内存中的新
	 * {@code McpOAuthConfig} 继续创建 client。
	 * </p>
	 * @param serverName server 名称
	 * @return 新注册的客户端凭证（含 {@code clientId}/{@code clientSecret} 与时间戳）
	 * @throws IllegalArgumentException server 不存在、非 remote 类型、或 oauth 配置缺失
	 * @throws IllegalStateException {@code authorizationServerMetadataUrl} 为空，或 metadata
	 * 中无 {@code registration_endpoint}（授权服务器不支持 DCR）时抛出
	 * @throws RuntimeException DCR HTTP 请求失败（含 4xx/5xx 响应）时抛出
	 */
	McpClientRegistration registerClient(String serverName);

}
