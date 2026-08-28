package com.yuemo.ai.chat.domain.model.capability.mcp;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;

import com.yuemo.ai.chat.domain.enums.McpTransportType;

/**
 * MCP server 配置值对象（sealed 多态：本地子进程 / 远程服务）。
 *
 * <p>
 * 对应 {@code ~/.yuemoagent/mcp.json} 中 {@code servers.{name}} 节点。通过 {@code type} 字段判别子类型，
 * 对齐项目多态序列化规范（{@code @JsonTypeInfo} + 接口常量 + 子类 {@code @JsonTypeName}）。
 * </p>
 *
 * <p>
 * 两种变体：
 * </p>
 * <ul>
 * <li>{@link Local} - stdio 本地子进程：通过 {@code command} 启动 MCP server 进程</li>
 * <li>{@link Remote} - SSE/StreamableHTTP 远程服务：通过 {@code url} 连接远程 MCP server</li>
 * </ul>
 *
 * <p>
 * {@code type()} 方法为计算属性（非 record component）， 不参与 Jackson 序列化——序列化时由
 * {@code @JsonTypeInfo} 自动写入 {@code type} 字段（值为 {@code "local"}/{@code "remote"}），
 * 反序列化时据此选择子类。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true)
public sealed interface McpServerConfig permits McpServerConfig.Local, McpServerConfig.Remote {

	/**
	 * type 字段常量：本地子进程
	 */
	String TYPE_LOCAL = "local";

	/**
	 * type 字段常量：远程服务
	 */
	String TYPE_REMOTE = "remote";

	/**
	 * server 名称（唯一标识，用作 mcp.json 的 key 与 {@code mcp__{name}__{tool}} 前缀）
	 */
	String name();

	/**
	 * 是否启用（false 时不参与连接，状态为 {@link McpConnectionStatus#DISABLED}）
	 */
	boolean enabled();

	/**
	 * 请求超时（毫秒，可为 null 表示用全局默认 {@code yuemo.mcp.default-timeout-ms}）
	 */
	Integer timeout();

	/**
	 * 传输类型（计算属性，由子类固定返回）
	 */
	McpTransportType type();

	/**
	 * 本地子进程配置（stdio transport）。
	 *
	 * <p>
	 * {@code McpClientFactory} 据此构造 {@code ServerParameters} +
	 * {@code StdioClientTransport}。 Windows 下 {@code npx}/{@code npm} 等 {@code .cmd} 批处理需
	 * {@code cmd.exe /c} 包装（由 factory 处理）。
	 * </p>
	 *
	 * @param name server 名称
	 * @param command 启动命令（第一个元素为可执行文件，其余为参数，如
	 * {@code ["npx","-y","@modelcontextprotocol/server-filesystem","/tmp"]}）
	 * @param cwd 子进程工作目录（可为 null，用进程 cwd）
	 * @param environment 环境变量（可为 null/空，compact constructor 规整为不可变空 Map）
	 * @param enabled 是否启用
	 * @param timeout 请求超时（ms，可为 null）
	 */
	@JsonTypeName(TYPE_LOCAL)
	record Local(String name, List<String> command, String cwd, Map<String, String> environment, boolean enabled,
			Integer timeout) implements McpServerConfig {

		public Local {
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("MCP server name 不能为空");
			}
			if (command == null || command.isEmpty()) {
				throw new IllegalArgumentException("MCP Local server [" + name + "] command 不能为空");
			}
			// 规整为不可变空 Map，避免外部 null 判断
			environment = environment == null ? Map.of() : Map.copyOf(environment);
			command = List.copyOf(command);
		}

		@Override
		public McpTransportType type() {
			return McpTransportType.LOCAL;
		}

	}

	/**
	 * 远程服务配置（SSE/StreamableHTTP transport）。
	 *
	 * <p>
	 * {@code McpClientFactory} 据此构造 {@code HttpClientStreamableHttpTransport}（优先）或
	 * {@code HttpClientSseClientTransport}（降级）。{@code oauth} 非空时启用 OAuth 2.0 授权码流程。
	 * </p>
	 *
	 * @param name server 名称
	 * @param url 远程 MCP server 地址（如 {@code https://mcp.github.com/sse}）
	 * @param headers 自定义请求头（可为 null/空，如 {@code {"Authorization":"Bearer ghp_xxx"}}）
	 * @param oauth OAuth 配置（可为 null，表示无需授权或用 headers 携带静态 token）
	 * @param enabled 是否启用
	 * @param timeout 请求超时（ms，可为 null）
	 */
	@JsonTypeName(TYPE_REMOTE)
	record Remote(String name, String url, Map<String, String> headers, McpOAuthConfig oauth, boolean enabled,
			Integer timeout) implements McpServerConfig {

		public Remote {
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("MCP server name 不能为空");
			}
			if (url == null || url.isBlank()) {
				throw new IllegalArgumentException("MCP Remote server [" + name + "] url 不能为空");
			}
			headers = headers == null ? Map.of() : Map.copyOf(headers);
		}

		@Override
		public McpTransportType type() {
			return McpTransportType.REMOTE;
		}

	}

}
