package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * MCP server 传输类型枚举。
 * <p>
 * 标识 MCP server 的底层 transport 协议，决定 {@code McpClientFactory} 创建哪种
 * {@code McpClientTransport}。编译期可完整枚举的稳定分类，适用枚举。
 * </p>
 *
 * <ul>
 * <li>{@code LOCAL} - 本地子进程：通过 stdio 启动 MCP server 子进程（command + args + env）</li>
 * <li>{@code REMOTE} - 远程服务：通过 SSE/StreamableHTTP 连接远程 MCP server（url +
 * headers/oauth）</li>
 * </ul>
 */
public enum McpTransportType {

	LOCAL("local", "本地子进程(stdio)"), REMOTE("remote", "远程(SSE/HTTP)");

	private final String code;

	private final String desc;

	McpTransportType(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException */
	public static McpTransportType fromCode(String code) {
		return Arrays.stream(values())
			.filter(type -> type.code.equals(code))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("未知的 MCP 传输类型 code: " + code));
	}

}
