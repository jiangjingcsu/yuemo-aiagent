package com.yuemo.ai.chat.starter.config;

import java.util.List;
import java.util.Set;

import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolRegistryImpl;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MCP Server 反向暴露配置：把项目内置工具暴露成 MCP server，供外部 MCP 客户端调用。
 *
 * <p>
 * <b>装配条件</b>：仅当 {@code yuemo.mcp.server.enabled=true} 时激活。该开关同时通过
 * {@code application.yml} 中的属性占位符 {@code spring.ai.mcp.server.enabled=${yuemo.mcp.server.enabled:false}}
 * 联动 Spring AI 官方 {@code McpServerAutoConfiguration}，确保两者同步开关。
 * </p>
 *
 * <p>
 * <b>转换链路</b>：注册一个 Spring AI {@link ToolCallbackProvider} bean，包装
 * {@link YuemoToolRegistryImpl} 的内置工具。Spring AI 的 {@code ToolCallbackConverterAutoConfiguration}
 * 自动收集所有 {@link ToolCallbackProvider} bean，调 {@code getToolCallbacks()} 拿
 * {@link ToolCallback} 列表，再用 {@code McpToolUtils.toSyncToolSpecification} 转成
 * {@code SyncToolSpecification}，最终注入 {@code McpSyncServer}。
 * </p>
 *
 * <p>
 * <b>白名单策略</b>：传 {@code toolRegistry.allToolNames()}（内置工具名集合）作为白名单。
 * {@link YuemoToolRegistryImpl#getTools(Set)} 按白名单过滤，内置工具名（如 "Read"/"Glob"）
 * 不匹配 MCP 客户端工具名（{@code mcp__{server}__{tool}}），故 MCP 客户端工具不会被反向暴露，
 * 避免循环。{@code ToolCallbackUtils.aggregateToolCallbacks} 还会额外过滤
 * {@code SyncMcpToolCallback}/{@code AsyncMcpToolCallback}（除非
 * {@code expose-mcp-client-tools=true}），双重保险。
 * </p>
 *
 * <p>
 * <b>已知限制</b>（ponytail: 当前架构的 ToolContext 依赖问题，未来升级路径见下方）：
 * </p>
 * <ul>
 * <li>{@code tools/list} 正常工作——仅返回工具元数据（name/description/inputSchema），无需
 * {@code ToolContext}。</li>
 * <li>{@code tools/call} 协议层工作——{@code McpToolUtils.toSyncToolSpecification} 包装的 callHandler
 * 会捕获所有异常返回 {@code isError=true} 的 {@code CallToolResult}，客户端能收到响应。</li>
 * <li><b>但工具执行会失败</b>：内置工具的 {@code DomainToolCallbackAdapter.call(String, ToolContext)}
 * 需要从 {@code ToolContext} 提取
 * {@code TOOL_CALL_ID_KEY}/{@code EVENT_LISTENER_KEY}/{@code WORKSPACE_KEY}/{@code SESSION_ID_KEY}
 * 等会话状态。MCP server 模式下外部客户端调 {@code tools/call} 时，
 * {@code McpToolUtils} 只注入 {@code exchange}（{@code TOOL_CONTEXT_MCP_EXCHANGE_KEY}），
 * 上述 key 缺失导致 NPE，被 catch 后返回 {@code isError=true} 响应。</li>
 * </ul>
 *
 * <p>
 * <b>升级路径</b>：要让 {@code tools/call} 真正执行内置工具，需要为 MCP server 模式设计独立的
 * ToolContext 注入策略（如使用默认 cwd + no-op {@code ToolEventListener} + 合成 sessionId/turnId）。
 * 这属于更大范围的架构变更，不在 Task 12 范围内。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["yuemo.mcp.server.enabled=true"] --> B["McpServerConfig 激活"]
 *     B --> C["注册 Spring AI ToolCallbackProvider bean"]
 *     C --> D["ToolCallbackConverterAutoConfiguration 收集"]
 *     D --> E["调 McpToolUtils.toSyncToolSpecification 转换"]
 *     E --> F["McpServerAutoConfiguration 注入 List SyncToolSpecification"]
 *     F --> G["McpSyncServer 注册工具"]
 *     G --> H["McpServerStreamableHttpWebFluxAutoConfiguration 暴露 /api/mcp/server 端点"]
 *     H --> I["外部 MCP 客户端 tools/list + tools/call"]
 * ```
 * @formatter:on
 */
@Configuration
@ConditionalOnProperty(name = "yuemo.mcp.server.enabled", havingValue = "true")
public class McpServerConfig {

	/**
	 * 注册 Spring AI {@link ToolCallbackProvider} bean，包装内置工具供 MCP server 反向暴露。
	 * <p>
	 * Spring AI 的 {@code ToolCallbackConverterAutoConfiguration} 自动收集所有
	 * {@link ToolCallbackProvider} bean，调 {@code getToolCallbacks()} 拿工具列表，用
	 * {@code McpToolUtils.toSyncToolSpecification} 转成 {@code SyncToolSpecification} 注入
	 * {@code McpSyncServer}。本 bean 不直接调用 {@code McpToolUtils}，转换由 Spring AI 自动配置完成（满足
	 * spec "用 McpToolUtils.toSyncToolSpecification 转换" 的要求）。
	 * </p>
	 * <p>
	 * 用 {@link ToolCallbackProvider#from(List)} 静态工厂构造不可变 provider，
	 * 启动期一次性快照内置工具列表（{@code YuemoToolRegistryImpl} 的 {@code callbacks} map 在启动期构建完成，运行期
	 * reload 仅替换 volatile 引用，不影响已快照的 provider）。
	 * </p>
	 * @param toolRegistry 内置工具注册中心（同时实现 {@code ToolRegistry} 与项目自己的
	 * {@code ToolCallbackProvider}）
	 * @return Spring AI {@link ToolCallbackProvider}，含所有内置工具回调
	 */
	@Bean
	public ToolCallbackProvider yuemoMcpServerToolCallbackProvider(YuemoToolRegistryImpl toolRegistry) {
		Set<String> allBuiltinNames = toolRegistry.allToolNames();
		List<ToolCallback> tools = toolRegistry.getTools(allBuiltinNames);
		return ToolCallbackProvider.from(tools);
	}

}
