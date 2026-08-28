package com.yuemo.ai.chat.application.command;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 创建会话命令。
 *
 * <p>
 * agent / provider / model 均为可选字段：非空时由应用层直接固化为 session 属性， 缺失时分别回落到
 * {@code agentRegistry.defaultAgent()} / {@code modelRegistry.defaultModel()}。 草稿态前端预选
 * agent/model 后， 发送首条消息创建会话时通过本命令同步到后端 session.meta， 避免修改全局 settings.json 的
 * defaultModel/defaultAgent。 标题默认"新会话"，首条 prompt 后异步生成并写回 meta。
 * </p>
 *
 * @param workspaceId 工作区 ID（必填，前端必须先创建 Workspace 再创建 Session）
 * @param permissionMode 初始权限模式（必填，前端草稿态当前生效值，无论是否修改过）。缺失由接口层校验拦截返回 400
 * @param agent 初始 agent 名称，可为 null（回退 defaultAgent）。草稿态前端预选时透传
 * @param provider 初始模型提供商，可为 null（回退 defaultModel）。需与 model 同时传或同时缺失
 * @param model 初始模型标识，可为 null（回退 defaultModel）。需与 provider 同时传或同时缺失
 * @param ttsEnabled 初始会话 TTS 播报开关，可为 null（视为 false）。草稿态语音模式激活时透传，避免首条回复丢失语音
 * @param toolMode 初始工具管理模式，可为 null（回落全局默认 hiddenTools.mode）。草稿态前端预选时透传
 */
public record CreateSessionCommand(WorkspaceId workspaceId, PermissionMode permissionMode, String agent,
		String provider, String model, Boolean ttsEnabled, ToolMode toolMode) {
}
