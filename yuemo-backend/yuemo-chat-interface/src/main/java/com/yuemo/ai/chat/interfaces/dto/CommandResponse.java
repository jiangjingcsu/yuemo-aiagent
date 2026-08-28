package com.yuemo.ai.chat.interfaces.dto;

import java.util.Arrays;
import java.util.List;

import com.yuemo.ai.chat.domain.enums.CommandType;
import com.yuemo.ai.chat.domain.enums.ResourceScope;

/**
 * Command 列表响应 DTO。
 *
 * @param commands 命令信息列表
 */
public record CommandResponse(List<CommandInfo> commands) {

	/**
	 * 从所有 CommandType 枚举成员构造响应。命令 source 固定为 {@link ResourceScope#EMBEDDED}。
	 */
	public static CommandResponse fromAll() {
		List<CommandInfo> infos = Arrays.stream(CommandType.values())
			.map(c -> new CommandInfo(c.code(), c.desc(), ResourceScope.EMBEDDED.code()))
			.toList();
		return new CommandResponse(infos);
	}

	/**
	 * 单个 Command 信息。
	 *
	 * @param name 命令名称（如 {@code help}）
	 * @param description 命令描述
	 * @param source 来源标识（固定 {@code embedded}）
	 */
	public record CommandInfo(String name, String description, String source) {
	}

}
