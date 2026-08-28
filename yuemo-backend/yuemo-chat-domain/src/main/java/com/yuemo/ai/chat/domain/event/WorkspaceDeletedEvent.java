package com.yuemo.ai.chat.domain.event;

import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * Workspace 删除领域事件。
 * <p>
 * 由 {@code YuemoJsonlWorkspaceRepository.deleteById} 在删除成功后发布， 供
 * {@code WorkspaceCwdResolver} 监听并清理缓存，解耦 Repository 与缓存装饰器之间的构造期循环依赖。
 * </p>
 *
 * @param workspaceId 被删除的工作区 ID
 */
public record WorkspaceDeletedEvent(WorkspaceId workspaceId) {
}
