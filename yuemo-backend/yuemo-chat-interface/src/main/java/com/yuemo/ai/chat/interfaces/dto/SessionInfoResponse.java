package com.yuemo.ai.chat.interfaces.dto;

import java.time.Instant;

import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 会话信息响应 DTO。
 * <p>
 * 不含 cost/tokens--token 与费用统计已迁移到独立的 SessionUsage 领域，通过 /usage 端点查询实时账本。
 * </p>
 *
 * @param id 会话 ID
 * @param title 会话标题，可 null
 * @param status 会话状态
 * @param workspaceId 工作区 ID（前端调用其他端点用）
 * @param directory 工作目录路径（前端显示用）
 * @param agent 当前 agent 名称，可 null
 * @param provider 模型提供商，可 null
 * @param model 模型名称，可 null
 * @param permissionMode 当前权限模式 code（default/accept_edits/plan/bypass_permissions）
 * @param ttsEnabled 本会话 TTS 语音播报开关
 * @param toolMode 本会话工具管理模式（all/hidden/search，创建后不可变，前端只读显示）
 * @param createdAt 创建时间
 * @param updatedAt 更新时间
 */
public record SessionInfoResponse(SessionId id, String title, String status, WorkspaceId workspaceId, String directory,
		String agent, String provider, String model, String permissionMode, boolean ttsEnabled, ToolMode toolMode,
		Instant createdAt, Instant updatedAt) {

	/** 从应用层结果转换 */
	public static SessionInfoResponse from(SessionResult result) {
		return new SessionInfoResponse(result.id(), result.title(), result.status(), result.workspaceId(),
				result.directory(), result.agent(), result.provider(), result.model(), result.permissionMode(),
				result.ttsEnabled(), result.toolMode(), result.createdAt(), result.updatedAt());
	}

}
