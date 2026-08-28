package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;

/**
 * MCP server 配置查询端口（driven port，只读）。
 *
 * <p>
 * 仅提供 {@code mcp.json} 配置的查询能力（getServer/listServers）， 不含运行时状态查询（resources/instructions
 * 等需要 client 已连接的数据）。 与 {@link McpRegistry} 的区别：
 * </p>
 * <ul>
 * <li>{@link McpRegistry}
 * 混装「配置查询」+「运行时状态查询」（listResources/readResource/listInstructions）， 供
 * application/interface 层获取完整运行时视图</li>
 * <li>本端口只含「配置查询」，供仅需配置的消费者使用（如 OAuth 授权流程）， 避免对运行时 registry 的依赖造成循环</li>
 * </ul>
 *
 * <p>
 * <b>存在理由</b>：解耦 {@code YuemoMcpOAuthProvider} 对
 * {@code YuemoMcpClientManager}（McpRegistry 实现）的 依赖。 OAuth 授权流程只需读
 * McpServerConfig.Remote.oauth()， 不需要 client 连接状态；而 McpRegistry 依赖 McpClientFactory →
 * McpOAuthPort → 回到 McpRegistry 形成循环。 抽出本端口后，{@code McpConfigLoader} （mcp.json 的 SSOT
 * 读取者）实现本端口， 循环被切断。
 * </p>
 *
 * <p>
 * <b>配置源</b>：实现方读 {@code mcp.json} 磁盘文件（SSOT）。 DCR 注册成功后由
 * {@code McpConfigLoader.saveServer} 回填磁盘，故 OAuth 授权时读到的是最新配置。
 * </p>
 */
public interface McpServerConfigPort {

	/**
	 * 按名称查询单个 MCP server 配置。
	 * @param name server 名称
	 * @return 配置（存在时），或 {@link Optional#empty()}（不存在时）
	 */
	Optional<McpServerConfig> getServer(String name);

	/**
	 * 列出所有已注册的 MCP server 配置（含 DISABLED 的）。
	 * @return server 配置列表
	 */
	List<McpServerConfig> listServers();

}
