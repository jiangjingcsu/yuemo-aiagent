package com.yuemo.ai.chat.application.result;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 应用上下文应用层结果。
 * <p>
 * 承载运行时上下文（context.json）三项字段，由 {@code ContextApplicationService} 产出， 供 interface 层
 * {@code ContextResponse} 转换为 REST 响应。 与 session 相关的 {@link ContextResult}（含
 * SectionInfo/MessageSummary/ToolInfo） 语义不同，故独立命名。
 * </p>
 *
 * @param lastCwd 上次使用的工作目录，null 表示未设置
 * @param currentWorkspaceId 当前工作区 ID，null 表示未选中
 * @param currentSessionId 当前会话 ID，null 表示未选中
 */
public record AppContextResult(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {
}
