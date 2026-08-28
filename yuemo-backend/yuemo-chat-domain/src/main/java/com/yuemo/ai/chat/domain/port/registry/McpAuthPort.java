package com.yuemo.ai.chat.domain.port.registry;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpAuthToken;

/**
 * MCP OAuth 凭证存储端口（driven port）。
 *
 * <p>
 * 定义 MCP server OAuth token 的持久化契约：按 server 名称加载/保存/删除 token。 由 infrastructure 层
 * {@code McpAuthFileStore} 实现，持久化到 {@code ~/.yuemoagent/mcp-auth.json}。
 * </p>
 *
 * <p>
 * 端口方法不依赖任何 Spring AI / MCP SDK 类型，仅使用 domain 层值对象， 确保领域层不被框架污染。
 * </p>
 */
public interface McpAuthPort {

	/**
	 * 按 server 名称加载已保存的 OAuth token。
	 * @param serverName server 名称
	 * @return token（存在时），或 {@link Optional#empty()}（不存在或未授权时）
	 */
	Optional<McpAuthToken> loadToken(String serverName);

	/**
	 * 保存或更新 OAuth token（覆盖写）。
	 * @param serverName server 名称
	 * @param token OAuth token
	 */
	void saveToken(String serverName, McpAuthToken token);

	/**
	 * 删除指定 server 的 OAuth token（断开/删除 server 时调用）。
	 * @param serverName server 名称
	 * @return 是否实际删除（true=存在并已删除，false=不存在）
	 */
	boolean removeToken(String serverName);

}
