package com.yuemo.ai.chat.application.result;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 工作区查询结果（出参）。
 *
 * @param id 工作区 ID
 * @param name 工作区名称
 * @param cwd 主工作目录（字符串形式）
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record WorkspaceResult(WorkspaceId id, String name, String cwd, Instant createdAt, Instant updatedAt) {
}
