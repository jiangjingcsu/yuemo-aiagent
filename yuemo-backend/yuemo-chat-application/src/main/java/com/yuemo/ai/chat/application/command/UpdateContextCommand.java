package com.yuemo.ai.chat.application.command;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 更新应用上下文命令（部分更新）。
 * <p>
 * 约定：字段为 null 表示不更新该字段，非 null（含空串）表示更新为该值。 这样前端只需传入变更字段，未传字段保持原值不变。
 * </p>
 * <p>
 * 原 {@code UpdatePreferencesCommand}，因 theme/trustedWorkspaces 迁入 ChatSettings，
 * 字段精简为运行时上下文三项。
 * </p>
 *
 * @param lastCwd 上次使用的工作目录，null 表示不更新
 * @param currentWorkspaceId 当前工作区 ID，null 表示不更新
 * @param currentSessionId 当前会话 ID，null 表示不更新
 */
public record UpdateContextCommand(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {
}
