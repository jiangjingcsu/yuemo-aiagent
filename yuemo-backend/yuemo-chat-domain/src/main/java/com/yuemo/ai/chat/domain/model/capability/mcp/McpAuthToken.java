package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.time.Instant;

/**
 * MCP server OAuth 2.0 token 值对象。
 *
 * <p>
 * 由 {@code YuemoMcpOAuthProvider} 在 OAuth 授权码流程完成后获得，持久化到
 * {@code ~/.yuemoagent/mcp-auth.json}（由 {@code McpAuthFileStore} 管理）。
 * {@code McpClientFactory} 连接 remote server 时从 {@code McpAuthPort} 读取此 token， 注入到 HTTP
 * 请求的 {@code Authorization: Bearer <accessToken>} 头。
 * </p>
 *
 * @param accessToken OAuth access token（注入到 Authorization 头）
 * @param refreshToken OAuth refresh token（access token 过期时用此换取新 token，可为 null）
 * @param expiresAt 过期时间（Instant，可为 null 表示永不过期或未知）
 * @param tokenType token 类型（通常为 "Bearer"）
 * @param scope 实际授权的 scope（可能与请求的 scope 不同）
 */
public record McpAuthToken(String accessToken, String refreshToken, Instant expiresAt, String tokenType, String scope) {

	/**
	 * 判断 token 是否已过期（含 60 秒提前量，避免请求时刚好过期）。
	 * @return true 表示已过期或即将过期，需 refresh
	 */
	public boolean isExpired() {
		return expiresAt != null && Instant.now().plusSeconds(60).isAfter(expiresAt);
	}

	/**
	 * 判断是否有有效的 access token（非空且未过期）。
	 */
	public boolean isValid() {
		return accessToken != null && !accessToken.isBlank() && !isExpired();
	}

}
