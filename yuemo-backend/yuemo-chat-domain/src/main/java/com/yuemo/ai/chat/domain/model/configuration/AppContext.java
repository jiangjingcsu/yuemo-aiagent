package com.yuemo.ai.chat.domain.model.configuration;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 应用运行时上下文（领域值对象，从 {@code ~/.yuemoagent/context.json} 加载）。
 * <p>
 * 承载应用「最近一次运行结束时所处的位置/现场」指针，用于下次启动时恢复现场： 上次激活的工作区、上次查看的会话、上次新建工作区用的工作目录。
 * 所有字段均由软件运行过程中自动写入，用户不主动编辑；与 {@link ChatSettings}（用户主动配置） 语义不同，分文件存储。
 * </p>
 * <p>
 * 原文件名为 preferences.json，因 theme/trustedWorkspaces 迁入 ChatSettings 后，
 * 剩余字段均为运行时状态指针而非用户偏好，故改名 context.json 以贴合实际语义。
 * </p>
 * <p>
 * 所有字段均可为 null，表示尚未设置（首次使用场景）。
 * </p>
 *
 * @param lastCwd 上次新建工作区使用的工作目录（下次新建工作区时作为默认填充值），null 表示未设置
 * @param currentWorkspaceId 上次激活的工作区 ID（启动时预热该项目级资源），null 表示未选中
 * @param currentSessionId 上次查看的会话 ID（重启后恢复到该对话框），null 表示未选中
 */
public record AppContext(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {

	/** 默认空上下文（context.json 不存在时使用） */
	public static AppContext empty() {
		return new AppContext(null, null, null);
	}

	/**
	 * 部分更新：null 字段保持原值，非 null 字段（含空串）覆盖。
	 * <p>
	 * 领域规则由值对象自身持有，应用层只需传入待覆盖字段，无需关心合并策略。
	 * </p>
	 * @param lastCwd 工作目录，null 表示不更新
	 * @param currentWorkspaceId 当前工作区 ID，null 表示不更新
	 * @param currentSessionId 当前会话 ID，null 表示不更新
	 * @return 合并后的新上下文
	 */
	public AppContext merge(String lastCwd, WorkspaceId currentWorkspaceId, SessionId currentSessionId) {
		return new AppContext(lastCwd != null ? lastCwd : this.lastCwd,
				currentWorkspaceId != null ? currentWorkspaceId : this.currentWorkspaceId,
				currentSessionId != null ? currentSessionId : this.currentSessionId);
	}

}
