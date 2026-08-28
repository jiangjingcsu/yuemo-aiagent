package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.result.AppContextResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 应用上下文响应 DTO。
 * <p>
 * 承载运行时上下文（context.json）的三项字段，前端启动时 GET 加载用于恢复上次工作现场。
 * </p>
 *
 * @param lastCwd 上次使用的工作目录，null 表示未设置
 * @param currentWorkspaceId 当前工作区 ID，null 表示未选中
 * @param currentSessionId 当前会话 ID，null 表示未选中
 */
public record ContextResponse(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {

	/** 从应用层结果转换 */
	public static ContextResponse from(AppContextResult result) {
		return new ContextResponse(result.lastCwd(), result.currentWorkspaceId(), result.currentSessionId());
	}

}
