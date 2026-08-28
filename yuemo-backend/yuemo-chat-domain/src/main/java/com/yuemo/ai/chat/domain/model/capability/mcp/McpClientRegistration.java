package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.time.Instant;
import java.util.List;

/**
 * RFC 7591 动态客户端注册（DCR）响应值对象。
 *
 * <p>
 * 由 {@code YuemoMcpOAuthProvider.registerClient(serverName)} 在 MCP server 未配置
 * {@code clientId} 且授权服务器声明支持 DCR 时返回，包含新注册客户端的凭证（
 * {@code clientId}/{@code clientSecret}）与元数据。
 * </p>
 *
 * <p>
 * 字段语义遵循 RFC 7591 §3.2.1：
 * </p>
 * <ul>
 * <li>{@code client_id}（必需）—— 注册服务器分配的客户端标识</li>
 * <li>{@code client_secret}（可选）—— public client 不返回；confidential client 必有</li>
 * <li>{@code client_id_issued_at}（可选）—— 客户端颁发时间（Unix 秒），可为 null</li>
 * <li>{@code client_secret_expires_at}（可选）—— secret 过期时间（Unix 秒，0 表示不过期），可为 null</li>
 * <li>{@code redirect_uris}（可选）—— 注册服务器回显的回调 URI 列表，可为空</li>
 * </ul>
 *
 * <p>
 * 调用方（{@code McpClientFactory.createRemoteClient}）拿到本对象后构造新的 {@link McpOAuthConfig} 覆盖原
 * {@code clientId}/{@code clientSecret} 继续创建 MCP client。 持久化到 {@code mcp.json} 由
 * {@code YuemoMcpOAuthProvider} 内部完成（注册 + 回填一体化， 避免调用方重复持久化）。
 * </p>
 *
 * @param clientId 客户端标识（RFC 7591 §3.2.1 {@code client_id}）
 * @param clientSecret 客户端密钥（RFC 7591 §3.2.1 {@code client_secret}，public client 时为 null）
 * @param clientIdIssuedAt 客户端颁发时间（RFC 7591 §3.2.1 {@code client_id_issued_at}，Unix 秒 →
 * {@link Instant}）
 * @param clientSecretExpiresAt secret 过期时间（RFC 7591 §3.2.1
 * {@code client_secret_expires_at}，Unix 秒 → {@link Instant}；0 表示不过期）
 * @param redirectUris 回调 URI 列表（RFC 7591 §3.2.1 {@code redirect_uris}，注册服务器可能回显或裁剪）
 */
public record McpClientRegistration(String clientId, String clientSecret, Instant clientIdIssuedAt,
		Instant clientSecretExpiresAt, List<String> redirectUris) {
}
