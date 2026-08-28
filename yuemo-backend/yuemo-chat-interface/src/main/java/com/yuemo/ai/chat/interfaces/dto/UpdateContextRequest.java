package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.command.UpdateContextCommand;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 更新应用上下文请求 DTO（部分更新）。
 * <p>
 * 所有字段可选：未传（JSON 中不存在该字段，反序列化为 null）表示不更新； 传非 null 值（含空串）表示更新为该值。
 * </p>
 * <p>
 * 值对象字段（{@link WorkspaceId}/{@link SessionId}）反序列化由 Jackson {@code @JsonCreator} 处理： JSON
 * 为 null 时字段直接为 null（不调用工厂方法），表示不更新； JSON 为非空字符串时调用工厂方法转换，非法值抛
 * {@link IllegalArgumentException}（由全局异常处理器翻译为 400）。
 * </p>
 *
 * @param lastCwd 上次使用的工作目录，null 表示不更新
 * @param currentWorkspaceId 当前工作区 ID，null 表示不更新
 * @param currentSessionId 当前会话 ID，null 表示不更新
 */
public record UpdateContextRequest(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {

	/** 转换为应用层命令（部分更新语义：null 表示不更新） */
	public UpdateContextCommand toCommand() {
		return new UpdateContextCommand(lastCwd, currentWorkspaceId, currentSessionId);
	}

}
