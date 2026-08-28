package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 命令 chip —— 用户在输入框通过 slash 菜单选中的会话操作命令。
 * <p>
 * 当前版本仅 {@code /help}，前端拦截后弹出帮助面板，不发后端。本类型为预留扩展点， 未来扩展 {@code /clear} 等命令时，后端在
 * ChatStreamOrchestrator.doStart 中按 name 分发到对应执行器。
 * </p>
 *
 * @param name 命令名称（不可为空，对应 CommandType.code）
 */
@JsonTypeName(MessagePart.COMMAND)
public record CommandPart(String name) implements MessagePart {

	public CommandPart {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("Command name 不能为空");
		}
	}

}
