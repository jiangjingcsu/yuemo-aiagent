package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;

/**
 * MCP 客户端管理端口（driving port）。
 *
 * <p>
 * 定义 MCP server 连接生命周期管理的领域契约：新增/连接/断开/删除 server， 查询状态与工具列表。由 infrastructure 层
 * {@code YuemoMcpClientManager} 实现，管理底层
 * {@code io.modelcontextprotocol.client.McpSyncClient} 的创建、初始化、关闭与状态机流转。
 * </p>
 *
 * <p>
 * 端口方法不依赖任何 Spring AI / MCP SDK 类型，仅使用 domain 层值对象， 确保领域层不被框架污染。
 * </p>
 *
 * <p>
 * 实现必须保证线程安全（connect/disconnect 与并发 status/tools 查询不互斥）。 工具列表变更时应发布
 * {@link com.yuemo.ai.chat.domain.model.capability.mcp.McpToolsChanged} 领域事件。
 * </p>
 *
 * <p>
 * OAuth 授权流程由独立的 {@link McpOAuthPort} 承载（{@code buildAuthorizationUrl} /
 * {@code exchangeCodeForToken}）， 不在本端口内，避免连接管理与授权流程耦合。
 * </p>
 */
public interface McpClientManager {

	/**
	 * 查询所有 MCP server 的运行时状态。
	 * @return server 名称 → 状态映射（含 DISABLED 的 server）
	 */
	Map<String, McpServerStatus> status();

	/**
	 * 按名称查询单个 MCP server 的运行时状态。
	 * @param name server 名称
	 * @return 状态（存在时），或 {@link Optional#empty()}（不存在时）
	 */
	Optional<McpServerStatus> getStatus(String name);

	/**
	 * 列出所有已连接（{@link com.yuemo.ai.chat.domain.enums.McpConnectionStatus#CONNECTED}）server
	 * 的工具。
	 * <p>
	 * 工具名已加 {@code mcp__{serverName}__{originalName}} 前缀，可直接用于 LLM 工具列表。
	 * </p>
	 * @return 所有已连接 server 的工具列表（未连接 server 不贡献工具）
	 */
	List<McpToolInfo> tools();

	/**
	 * 新增 MCP server 并立即连接。
	 * <p>
	 * 若 {@code config.enabled()} 为 false，仅持久化配置，状态置为 DISABLED 不连接。 若为 true，立即发起连接
	 * （transport + initialize + listTools），连接结果反映在返回的 status 中。
	 * </p>
	 * @param config server 配置
	 * @return 连接后的状态（CONNECTED / FAILED / DISABLED）
	 */
	McpServerStatus add(McpServerConfig config);

	/**
	 * 连接已存在的 server（手动重连或首次连接 DISABLED 的 server）。
	 * @param name server 名称
	 * @return 连接后的状态
	 * @throws IllegalArgumentException server 不存在时抛出
	 */
	McpServerStatus connect(String name);

	/**
	 * 断开 server 连接（不删除配置），状态置为 DISABLED。
	 * <p>
	 * 关闭底层 {@code McpSyncClient}（含 stdio 子进程回收），释放资源。
	 * </p>
	 * @param name server 名称
	 * @return 断开后的状态（DISABLED）
	 * @throws IllegalArgumentException server 不存在时抛出
	 */
	McpServerStatus disconnect(String name);

	/**
	 * 删除 server（断开连接 + 移除配置）。
	 * <p>
	 * 先断开底层 client（回收子进程），再从配置中移除。删除后该 server 不再出现在 {@link #status()} 中。
	 * </p>
	 * @param name server 名称
	 * @throws IllegalArgumentException server 不存在时抛出
	 */
	void remove(String name);

	/**
	 * 清除指定 server 的 needs-auth 缓存（OAuth 授权成功后调用）。
	 * <p>
	 * server 处于 {@link com.yuemo.ai.chat.domain.enums.McpConnectionStatus#NEEDS_AUTH}
	 * 状态时， {@code connectInternal} 入口会检查 needs-auth 缓存（TTL 15 分钟），未过期直接返回 NEEDS_AUTH
	 * 不发连接。 OAuth 授权成功后调用本方法清缓存，下次 {@link #connect} 即可重新发起连接。
	 * </p>
	 * <p>
	 * 不存在的 server 为 noop，不抛异常。
	 * </p>
	 * @param serverName server 名称
	 */
	void clearNeedsAuthCache(String serverName);

}
