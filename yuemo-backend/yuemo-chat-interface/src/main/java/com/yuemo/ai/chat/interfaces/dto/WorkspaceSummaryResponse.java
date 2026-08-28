package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.result.WorkspaceSummaryResult;

/**
 * 工作区摘要响应 DTO（含 session 计数）。
 *
 * @param id 工作区 ID
 * @param name 工作区名称
 * @param path 主工作目录（字符串形式）
 * @param sessionCount 主 session 数量
 */
public record WorkspaceSummaryResponse(String id, String name, String path, long sessionCount) {

	/** 从应用层结果转换 */
	public static WorkspaceSummaryResponse from(WorkspaceSummaryResult result) {
		return new WorkspaceSummaryResponse(result.id(), result.name(), result.cwd(), result.sessionCount());
	}

}
