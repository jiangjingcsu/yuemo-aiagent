package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 用户面向的会话操作命令类型枚举。
 * <p>
 * 与 CQRS 风格的 {@code SessionCommandHandler}（内部会话命令处理器）不同，本枚举标识用户在输入框通过 {@code /xxx}
 * 触发的会话操作命令（如 {@code /help}）。当前版本仅 {@link #HELP}，前端拦截后弹出帮助面板，不发后端； 未来扩展（如
 * {@code /clear}、{@code /compact} 等）只需在枚举增加成员并实现对应执行器。
 * </p>
 *
 * <p>
 * 命令的特征：
 * <ul>
 * <li>source 固定为 {@link ResourceScope#EMBEDDED}（内置，不分级）</li>
 * <li>无配置文件、无 markdown content（区别于 Skill）</li>
 * <li>选中后前端以 chip 形式显示，Enter 发送时按类型执行</li>
 * </ul>
 * </p>
 */
public enum CommandType {

	/**
	 * 显示帮助信息：弹出帮助面板，展示命令清单 + 技能清单。前端拦截，不发后端。
	 */
	HELP("help", "显示帮助信息");

	private final String code;

	private final String desc;

	CommandType(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	public static CommandType fromCode(String code) {
		for (CommandType cmd : values()) {
			if (cmd.code.equals(code)) {
				return cmd;
			}
		}
		throw new IllegalArgumentException("未知的 CommandType: " + code);
	}

}
