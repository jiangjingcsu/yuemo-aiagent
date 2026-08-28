package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceContent;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceInfo;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpResourceTemplate;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerInstructions;

/**
 * MCP 配置注册端口（查询端口 / driven port）。
 *
 * <p>
 * 提供已注册 MCP server 的<b>配置与运行时数据</b>查询能力，供 application 层与 interface 层使用。 与
 * {@link McpClientManager} 的区别：本端口只读（list/get + reload +
 * resources/instructions），不含写操作与连接生命周期；
 * 后者负责写操作（add/connect/disconnect/remove）与运行时状态查询（status/tools）。
 * </p>
 *
 * <p>
 * 继承 {@link Reloadable}：当 {@code mcp.json} 文件变更时，调用 {@link #reload()} 刷新内存配置快照。
 * 进行中的请求使用旧快照不受影响，新请求拿到最新配置。
 * </p>
 *
 * <p>
 * 返回类型均为 domain 层值对象，不泄露 infrastructure 层的 Spring AI / MCP SDK 类型。
 * </p>
 */
public interface McpRegistry extends Reloadable {

	/** Skill 资源 URI scheme：以 {@code skill://} 开头的 MCP 资源视为 MCP Skill */
	String SKILL_URI_SCHEME = "skill://";

	/**
	 * 列出所有已注册的 MCP server 配置（含 DISABLED 的）。
	 * @return server 配置列表（按 name 排序）
	 */
	List<McpServerConfig> listServers();

	/**
	 * 按名称查询单个 MCP server 配置。
	 * @param name server 名称
	 * @return 配置（存在时），或 {@link Optional#empty()}（不存在时）
	 */
	Optional<McpServerConfig> getServer(String name);

	/**
	 * 列出指定 server 暴露的所有资源（resources）。
	 * <p>
	 * 调用 MCP SDK {@code client.listResources()}，转换 MCP SDK 类型为 domain 值对象
	 * {@link McpResourceInfo}。 server 不存在或未连接时返回空列表；调用异常时返回空列表（不打断 LLM 工具调用流程）。
	 * </p>
	 * @param serverName server 名称
	 * @return 资源元信息列表（server 不存在/未连接/调用异常时返回空列表）
	 */
	List<McpResourceInfo> listResources(String serverName);

	/**
	 * 列出指定 server 暴露的所有资源模板（resource templates）。
	 * <p>
	 * 调用 MCP SDK {@code client.listResourceTemplates()}，转换 MCP SDK 类型为 domain 值对象
	 * {@link McpResourceTemplate}。 server 不存在或未连接时返回空列表；调用异常时返回空列表。
	 * </p>
	 * @param serverName server 名称
	 * @return 资源模板列表（server 不存在/未连接/调用异常时返回空列表）
	 */
	List<McpResourceTemplate> listResourceTemplates(String serverName);

	/**
	 * 读取指定 server 的单个资源内容。
	 * <p>
	 * 调用 MCP SDK {@code client.readResource(uri)}，转换 MCP SDK 类型为 domain 值对象
	 * {@link McpResourceContent}。 server 不存在/未连接/调用异常/资源不存在时返回 {@link Optional#empty()}。
	 * </p>
	 * @param serverName server 名称
	 * @param uri 资源 URI（由 {@link #listResources} 或 {@link #listResourceTemplates} 拼接得到）
	 * @return 资源内容（存在时），或 {@link Optional#empty()}（不存在或异常时）
	 */
	Optional<McpResourceContent> readResource(String serverName, String uri);

	/**
	 * 列出所有已连接（CONNECTED）server 的 instructions。
	 * <p>
	 * 由 {@code McpInstructionsSectionProvider} 调用，把 server 的 instructions 注入 system
	 * prompt 的 {@code <mcp_instructions>} 块。每项含 serverName、instructions 文本与该 server
	 * 暴露的带前缀工具名列表 （供 SectionProvider 按 permission 过滤：若所有工具均被禁用，则不注入该 server 的
	 * instructions）。
	 * </p>
	 * <p>
	 * 未连接的 server 不贡献 instructions；server 未提供 instructions 时（initialize 响应无 instructions
	 * 字段）， {@link McpServerInstructions#instructions()} 为空字符串，由调用方决定是否过滤掉。
	 * </p>
	 * @return 所有已连接 server 的 instructions 列表（按 serverName 排序）
	 */
	List<McpServerInstructions> instructions();

	/**
	 * 列出指定 server 暴露的 {@code skill://} 资源（即 MCP Skills）。
	 * <p>
	 * 从 {@link #listResources(String)} 结果中过滤 URI 以 {@code skill://} 开头的资源， 供
	 * {@code McpSkillLoader} 读取资源内容并转换为本地 {@code SkillDefinition} 使用。 server 不存在/未连接
	 * /调用异常时返回空列表（与 {@link #listResources} 一致的容错策略）。
	 * </p>
	 * <p>
	 * 与 {@link #listResources(String)} 的区别：本方法仅返回 skill 资源子集， 避免调用方再次过滤；语义上等价于
	 * {@code listResources(serverName).stream().filter(r -> r.uri().startsWith("skill://")).toList()}。
	 * </p>
	 * @param serverName server 名称
	 * @return skill 资源元信息列表（server 不暴露 skill 资源时返回空列表）
	 */
	List<McpResourceInfo> listSkillResources(String serverName);

}
