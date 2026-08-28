package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

import java.time.Instant;

/**
 * 工作区响应 DTO。
 *
 * @param id 工作区 ID
 * @param name 工作区名称
 * @param cwd 主工作目录（字符串形式）
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record WorkspaceResponse(WorkspaceId id, String name, String cwd, Instant createdAt, Instant updatedAt) {

	/** 从应用层结果转换 */
	public static WorkspaceResponse from(WorkspaceResult result) {
		return new WorkspaceResponse(result.id(), result.name(), result.cwd(), result.createdAt(), result.updatedAt());
	}

}
