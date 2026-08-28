package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.command.CreateSessionCommand;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import jakarta.validation.constraints.NotNull;

/**
 * 创建会话请求 DTO。
 *
 * <p>
 * 承载 workspaceId + permissionMode + 可选 agent/provider/model/ttsEnabled。
 * agent/provider/model 非空时由应用层直接固化为 session 属性，缺失时回落到 defaultAgent/defaultModel。 草稿态前端预选
 * agent/model 后，发送首条消息创建会话时通过 本请求同步到后端 session.meta，避免修改全局 settings.json 的
 * defaultModel/defaultAgent。 ttsEnabled 为草稿态语音模式激活时透传的初始播报开关，避免首条 AI 回复丢失语音。 标题默认"新会话"，
 * 首条 prompt 后异步生成。
 * </p>
 *
 * @param workspaceId 工作区 ID（必填，前端必须先创建 Workspace 再创建 Session）
 * @param permissionMode 初始权限模式 code（必填，前端必发草稿当前生效值，无论是否修改过）。缺失返回 400。 Jackson 通过
 * PermissionMode.fromCode 反序列化
 * @param agent 初始 agent 名称，可为 null（回退 defaultAgent）
 * @param provider 初始模型提供商，可为 null（回退 defaultModel）。需与 model 同时传或同时缺失
 * @param model 初始模型标识，可为 null（回退 defaultModel）。需与 provider 同时传或同时缺失
 * @param ttsEnabled 初始会话 TTS 播报开关，可为 null（视为 false）。草稿态语音模式激活时透传，避免首条回复丢失语音
 * @param toolMode 初始工具管理模式 code（all/hidden/search），可为 null（回落全局默认
 * hiddenTools.mode）。草稿态前端预选时透传
 */
public record CreateSessionRequest(@NotNull WorkspaceId workspaceId, @NotNull PermissionMode permissionMode,
		String agent, String provider, String model, Boolean ttsEnabled, ToolMode toolMode) {

	/** 转换为应用层命令 */
	public CreateSessionCommand toCommand() {
		return new CreateSessionCommand(workspaceId, permissionMode, agent, provider, model, ttsEnabled, toolMode);
	}

}
