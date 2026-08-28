package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * MCP server 连接状态枚举。
 * <p>
 * 标识单个 MCP server 在 {@code YuemoMcpClientManager} 中的生命周期状态， 用于前端展示与状态机流转判定。
 * 编译期可完整枚举的稳定状态集合，适用枚举。
 * </p>
 *
 * <p>
 * 状态流转（对齐 opencode MCP 状态机）：
 * </p>
 * <ul>
 * <li>{@code DISABLED} - 已禁用：配置 {@code enabled=false}，不参与连接</li>
 * <li>{@code CONNECTING} - 连接中：正在建立 transport + initialize + listTools</li>
 * <li>{@code CONNECTED} - 已连接：握手成功且工具列表已拉取，可被 LLM 调用</li>
 * <li>{@code NEEDS_AUTH} - 需授权：连接时收到 401/Unauthorized，需用户完成 OAuth 授权后重连</li>
 * <li>{@code FAILED} - 连接失败：连接/握手/listTools 异常（非 401），或自动重连 5 次仍失败</li>
 * </ul>
 *
 * <p>
 * NEEDS_AUTH 状态机：{@code CONNECTING} 收到 401 时置 {@code NEEDS_AUTH} 并写 needs-auth 缓存（TTL 15
 * 分钟）， 缓存未过期期间再次 connect 直接返回 {@code NEEDS_AUTH} 不发连接；OAuth 授权成功后调用
 * {@code clearNeedsAuthCache} 清缓存，状态可流转回 {@code CONNECTING} 重新发起连接。
 * </p>
 */
public enum McpConnectionStatus {

	DISABLED("disabled", "已禁用"), CONNECTING("connecting", "连接中"), CONNECTED("connected", "已连接"),
	NEEDS_AUTH("needs_auth", "需授权"), FAILED("failed", "连接失败");

	private final String code;

	private final String desc;

	McpConnectionStatus(String code, String desc) {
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
	public static McpConnectionStatus fromCode(String code) {
		return Arrays.stream(values())
			.filter(status -> status.code.equals(code))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("未知的 MCP 连接状态 code: " + code));
	}

}
