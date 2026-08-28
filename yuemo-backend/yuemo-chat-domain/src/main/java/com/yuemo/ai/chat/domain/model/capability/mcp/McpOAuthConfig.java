package com.yuemo.ai.chat.domain.model.capability.mcp;

/**
 * MCP server OAuth 2.0 配置值对象。
 *
 * <p>
 * 仅 {@code REMOTE} 类型的 server 可能携带此配置。当远程 MCP server 返回 401 Unauthorized 时，
 * {@code YuemoMcpClientManager} 据此启动 OAuth 2.0 授权码流程：前端调用 {@code POST
 * /api/mcp/servers/{name}/auth} 获取授权 URL，浏览器跳转授权页， 用户授权后 OAuth server 回调
 * {@code GET /api/mcp/oauth/callback?code=xxx&state=xxx}， 后端用 code 换 token 并持久化到
 * {@code ~/.yuemoagent/mcp-auth.json}，随后重连 server。
 * </p>
 *
 * <p>
 * {@code clientId}/{@code clientSecret} 可为 {@code null}：部分 MCP server 支持 RFC 7591
 * 动态客户端注册（DCR）， 首次连接时由 {@code YuemoMcpOAuthProvider} 自动注册并回填到 {@code mcp.json}。 DCR
 * 触发条件：{@code clientId} 为空 <b>且</b> {@code authorizationServerMetadataUrl} 非空。
 * </p>
 *
 * <p>
 * {@code authorizationServerMetadataUrl}（RFC 8414 metadata 发现端点）非空时，
 * {@code YuemoMcpOAuthProvider} 会先 GET 该 URL 查找 {@code registration_endpoint}， 再向其 POST
 * 注册客户端（RFC 7591）。该字段独立于 {@code authorizationUrl}/{@code tokenUrl}—— 后者是 OAuth 流程端点，前者是
 * metadata 发现端点，二者职责不同。
 * </p>
 *
 * <p>
 * 回调端点复用主应用的 {@code GET /api/mcp/oauth/callback}，{@code redirectUri} 为完整 URI（含端口路径）。
 * </p>
 *
 * @param clientId OAuth client_id（可为 null，表示需动态注册）
 * @param clientSecret OAuth client_secret（可为 null）
 * @param scope 授权范围（如 "read"、"repo"，可为 null）
 * @param redirectUri 回调 URI（如 {@code http://127.0.0.1:8080/api/mcp/oauth/callback}）
 * @param authorizationUrl OAuth 2.0 授权端点 URL（如
 * {@code https://api.notion.com/v1/oauth/authorize}）
 * @param tokenUrl OAuth 2.0 token 端点 URL（如 {@code https://api.notion.com/v1/oauth/token}）
 * @param authorizationServerMetadataUrl RFC 8414 授权服务器 metadata 发现端点 URL（如
 * {@code https://api.notion.com/v1/.well-known/oauth-authorization-server}）。可为 null， 为
 * null 时不触发 DCR；非 null 且 {@code clientId} 为空时触发 DCR
 */
public record McpOAuthConfig(String clientId, String clientSecret, String scope, String redirectUri,
		String authorizationUrl, String tokenUrl, String authorizationServerMetadataUrl) {
}
