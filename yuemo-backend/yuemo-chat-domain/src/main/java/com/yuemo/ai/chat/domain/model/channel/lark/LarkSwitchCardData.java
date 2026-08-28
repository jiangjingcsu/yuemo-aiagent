package com.yuemo.ai.chat.domain.model.channel.lark;

import java.util.List;

/**
 * 飞书切换卡片（一卡两区块）的数据载体（领域值对象）。
 * <p>
 * 用户发送 {@code /yuemo} 指令后，应用层组装本对象交给 transport 渲染为交互卡片： 上区块为<b>已绑定工作区</b>按钮列表
 * （点选切换激活工作区，已排除当前激活工作区——切换当前工作区无意义，当前工作区仅在标签区展示）、 下区块为<b>当前激活工作区下的 会话</b>按钮列表（点选切换当前会话）。
 * 卡片每次交互后由应用层重新组装并发送（工作区切换后下区块会话列表随之刷新）。
 * </p>
 *
 * @param activeWorkspaceId 当前激活工作区 ID（会话区块的归属范围）
 * @param activeWorkspaceName 当前激活工作区展示名（卡片标题展示）
 * @param workspaces 可切换工作区按钮列表（复用 {@link LarkBindOption}：workspaceId + name；已排除当前激活工作区，
 * 仅绑定一个工作区时为空列表）
 * @param activeSessionId 当前激活会话 ID（当前用户在当前工作区下绑定的会话）
 * @param activeSessionName 当前激活会话展示名
 * @param sessions 当前激活工作区下的会话按钮列表
 */
public record LarkSwitchCardData(String activeWorkspaceId, String activeWorkspaceName, List<LarkBindOption> workspaces,
		String activeSessionId, String activeSessionName, List<LarkSessionOption> sessions) {

	public LarkSwitchCardData {
		if (activeWorkspaceId == null || activeWorkspaceId.isBlank()) {
			throw new IllegalArgumentException("activeWorkspaceId 不能为空");
		}
		if (activeWorkspaceName == null || activeWorkspaceName.isBlank()) {
			throw new IllegalArgumentException("activeWorkspaceName 不能为空");
		}
		if (workspaces == null) {
			throw new IllegalArgumentException("workspaces 不能为 null（可切换工作区列表，可为空列表）");
		}
		if (sessions == null) {
			throw new IllegalArgumentException("sessions 不能为 null（可为空列表）");
		}
	}

}
