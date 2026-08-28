package com.yuemo.ai.chat.interfaces.dto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.McpConnectionStatus;
import com.yuemo.ai.chat.domain.enums.McpTransportType;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerConfig;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpServerStatus;
import com.yuemo.ai.chat.domain.model.capability.mcp.McpToolInfo;

/**
 * MCP 相关响应 DTO 集合。
 *
 * <p>
 * 按现有 DTO 模式：record + static from() 工厂方法，避免泄露 domain 层值对象到 interface 层边界之外。
 * </p>
 */
public final class McpResponses {

	private McpResponses() {
	}

	/**
	 * 单个 MCP server 状态响应。
	 *
	 * @param name server 名称
	 * @param status 连接状态 code（{@link McpConnectionStatus#code()}）
	 * @param error 错误信息（连接失败时非 null）
	 * @param toolCount 工具数量
	 * @param enabled 是否启用
	 * @param transport 传输类型 code（{@link McpTransportType#code()}）
	 */
	public record ServerStatusResponse(String name, String status, String error, int toolCount, boolean enabled,
			String transport) {

		/** 从 domain 值对象 + 配置转换 */
		public static ServerStatusResponse from(McpServerStatus status, McpServerConfig config) {
			return new ServerStatusResponse(status.name(), status.status().code(), status.error(), status.toolCount(),
					config.enabled(), config.type().code());
		}

	}

	/**
	 * MCP server 详情响应（含配置）。
	 *
	 * @param status 状态信息
	 * @param config server 配置（直接透传 McpServerConfig，由 Jackson 多态序列化）
	 */
	public record ServerDetailResponse(ServerStatusResponse status, McpServerConfig config) {

		public static ServerDetailResponse from(McpServerStatus status, McpServerConfig config) {
			return new ServerDetailResponse(ServerStatusResponse.from(status, config), config);
		}

	}

	/**
	 * MCP 工具信息响应。
	 *
	 * @param name 带前缀的工具名（{@code mcp__{server}__{tool}}）
	 * @param originalName 原始工具名（server 端定义的）
	 * @param description 工具描述
	 * @param serverName 所属 server 名称
	 */
	public record ToolInfoResponse(String name, String originalName, String description, String serverName) {

		public static ToolInfoResponse from(McpToolInfo tool) {
			return new ToolInfoResponse(tool.name(), tool.originalName(), tool.description(), tool.serverName());
		}

	}

	/**
	 * 新增 MCP server 请求体。
	 * <p>
	 * 直接用 {@link McpServerConfig} 作为请求体（借助其多态反序列化）， 前端 POST 时在 body 中携带
	 * {@code type: "local"|"remote"} + 对应字段。
	 * </p>
	 */
	public record AddServerRequest(McpServerConfig server) {

		public AddServerRequest {
			if (server == null) {
				throw new IllegalArgumentException("server 不能为空");
			}
		}

	}

	/**
	 * 工具列表按 server 分组响应。
	 *
	 * @param serverName server 名称
	 * @param tools 该 server 的工具列表
	 */
	public record ServerToolsResponse(String serverName, List<ToolInfoResponse> tools) {

		public static List<ServerToolsResponse> groupByServer(List<McpToolInfo> tools) {
			Map<String, List<ToolInfoResponse>> grouped = new LinkedHashMap<>();
			for (McpToolInfo tool : tools) {
				grouped.computeIfAbsent(tool.serverName(), k -> new ArrayList<>()).add(ToolInfoResponse.from(tool));
			}
			return grouped.entrySet()
				.stream()
				.map(e -> new ServerToolsResponse(e.getKey(), List.copyOf(e.getValue())))
				.toList();
		}

	}

	/**
	 * OAuth 授权 URL 响应。
	 *
	 * @param authorizationUrl 完整授权 URL（前端用 shell.openExternal 打开浏览器）
	 */
	public record AuthUrlResponse(String authorizationUrl) {
	}

	/**
	 * MCP 工具列表变更事件 SSE 推送载荷。
	 *
	 * @param type 事件类型（固定 {@code mcp.tools.changed}）
	 * @param serverName 发生变更的 server 名称
	 * @param timestamp 事件时间戳（ISO-8601）
	 */
	public record ToolsChangedEvent(String type, String serverName, String timestamp) {
	}

}
