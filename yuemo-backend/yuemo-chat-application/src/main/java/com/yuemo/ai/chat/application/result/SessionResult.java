package com.yuemo.ai.chat.application.result;

import java.time.Instant;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 会话查询结果（出参）。
 * <p>
 * 对齐 opencode 的 SessionInfo 概念。 不含消息列表--消息通过 /message 端点分页查询；不含 cost/tokens--token
 * 与费用统计已迁移到独立的 SessionUsage 领域， 通过 /usage 端点查询实时账本。
 * </p>
 * <p>
 * ID 字段使用值对象类型，Jackson 通过 {@code @JsonValue} 自动序列化为字符串形式，与前端协议一致。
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
public record SessionResult(SessionId id, String title, String status, WorkspaceId workspaceId, String directory,
		String agent, String provider, String model, String permissionMode, boolean ttsEnabled, ToolMode toolMode,
		Instant createdAt, Instant updatedAt) {

	/**
	 * 从 Session 聚合根 + Workspace 聚合根构建结果。
	 * <p>
	 * 重构后 Session 只持有 WorkspaceId 引用（对齐 DDD "聚合根间只引用标识"原则），cwd 由 Workspace 派生。directory
	 * 字段仍保留供前端显示，但派生路径从 session.location().directory() 改为 workspace.cwd()。
	 * </p>
	 */
	public static SessionResult from(Session session, Workspace workspace) {
		ModelSelector modelSelector = session.model();
		String provider = modelSelector != null ? modelSelector.provider() : null;
		String modelName = modelSelector != null ? modelSelector.model() : null;
		PermissionMode mode = session.permissionMode();
		return new SessionResult(session.id(), session.title(), session.status().code(), session.workspaceId(),
				workspace.cwd().toString(), session.agent(), provider, modelName,
				mode != null ? mode.code() : PermissionMode.DEFAULT.code(), session.ttsEnabled(), session.toolMode(),
				session.timestamps().createdAt(), session.timestamps().updatedAt());
	}

}
