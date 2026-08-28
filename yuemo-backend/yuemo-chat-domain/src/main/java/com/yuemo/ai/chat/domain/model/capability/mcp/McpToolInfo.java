package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.util.Collection;
import java.util.Optional;

/**
 * MCP 工具信息值对象（领域用，不依赖 Spring AI 类型）。
 *
 * <p>
 * 由 {@code YuemoMcpClientManager.tools()} 返回，供 {@code McpRegistry} 与前端展示使用。 与 Spring AI 的
 * {@code ToolCallback} 解耦——后者仅在 infrastructure 层使用。
 * </p>
 *
 * <p>
 * 命名策略：{@code name} = {@code mcp__{serverName}__{originalName}}， 与内置 PascalCase 工具明显区分，
 * 避免冲突，对齐 MCP 社区惯例。{@code originalName} 保留原始工具名，供 {@code callTool} 时回传给 MCP server。
 * </p>
 *
 * <p>
 * 工具名生成逻辑集中在本类的 {@link #prefixedName(String, String)} 静态方法， 由
 * {@code YuemoMcpClientManager.fetchTools} 与
 * {@code YuemoMcpToolCallbackProvider.rebuildCache} 共用， 保证 Agent 黑名单、前端展示、工具调用链路三方命名统一。
 * </p>
 *
 * @param name 带前缀的完整工具名（{@code mcp__{serverName}__{originalName}}）
 * @param originalName MCP server 返回的原始工具名（不带前缀）
 * @param description 工具描述（来自 MCP server 的 tool.description）
 * @param serverName 归属的 MCP server 名称
 */
public record McpToolInfo(String name, String originalName, String description, String serverName) {

	/** 工具名前缀，对齐 MCP 社区惯例 */
	public static final String TOOL_NAME_PREFIX = "mcp__";

	/** 工具名中 server 与原始工具名的分隔符 */
	public static final String TOOL_NAME_SEPARATOR = "__";

	/**
	 * 生成带前缀的 MCP 工具名：{@code mcp__{sanitize(serverName)}__{originalName}}。
	 * <p>
	 * {@code sanitize} 将 server 名中非字母数字下划线字符替换为下划线，保证工具名合法（仅 ASCII 字母数字下划线）。
	 * </p>
	 * <p>
	 * ponytail: 简单正则替换，覆盖常见场景（连字符、点号、空格等）。 不做 Unicode 归一化，若 server 名含中文等非 ASCII
	 * 字符会全部替换为下划线（天花板，后续可升级为音译）。
	 * </p>
	 * @param serverName MCP server 名称
	 * @param originalName MCP server 返回的原始工具名
	 * @return 带前缀的完整工具名
	 */
	public static String prefixedName(String serverName, String originalName) {
		return TOOL_NAME_PREFIX + sanitize(serverName) + TOOL_NAME_SEPARATOR + originalName;
	}

	/**
	 * 清理 server 名称为合法工具名前缀片段（仅字母数字下划线，其余替换为下划线）。
	 */
	private static String sanitize(String name) {
		return name.replaceAll("[^a-zA-Z0-9_]", "_");
	}

	/**
	 * 从带前缀工具名反查所属 MCP server 名称。
	 * <p>
	 * 工具名形如 {@code mcp__{sanitize(server)}__{originalTool}}。由于 {@link #sanitize} 会把
	 * server 名中的 特殊字符替换为下划线、原始工具名也可能含下划线，朴素字符串拆分存在歧义（如 server {@code a} + 工具 {@code b__c}
	 * 与 server {@code a__b} + 工具 {@code c} 会生成相同前缀）。故改为遍历所有已注册 server， 用
	 * {@code sanitize(serverName)} 做前缀匹配：唯一命中才返回对应 server（0 个或 2+ 个候选视为无法判定）。
	 * </p>
	 * @param prefixedName 带前缀的 MCP 工具名（{@code mcp__...}）；非 MCP 工具返回空
	 * @param registeredServerNames 所有已注册 server 名称（含 DISABLED/FAILED/NEEDS_AUTH 等未连接状态）
	 * @return 唯一命中的 server 名称；无法判定时返回 {@link Optional#empty()}
	 */
	public static Optional<String> findServer(String prefixedName, Collection<String> registeredServerNames) {
		if (prefixedName == null || !prefixedName.startsWith(TOOL_NAME_PREFIX)) {
			return Optional.empty();
		}
		String rest = prefixedName.substring(TOOL_NAME_PREFIX.length());
		String matched = null;
		int count = 0;
		for (String serverName : registeredServerNames) {
			if (rest.startsWith(sanitize(serverName) + TOOL_NAME_SEPARATOR)) {
				matched = serverName;
				count++;
			}
		}
		return count == 1 ? Optional.ofNullable(matched) : Optional.empty();
	}

}
