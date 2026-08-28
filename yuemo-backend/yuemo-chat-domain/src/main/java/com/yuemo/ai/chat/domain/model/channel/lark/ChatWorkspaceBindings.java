package com.yuemo.ai.chat.domain.model.channel.lark;

import java.util.Map;
import java.util.Optional;

/**
 * 飞书会话绑定的工作区集合 + 激活指针（领域值对象）。
 * <p>
 * 一个飞书会话可以绑定多个项目（工作区），通过 {@link #activeWorkspaceId()} 记录当前激活的工作区， 切换时仅移动指针、不
 * 删除其它绑定。workspace 键为 Agent 的 {@code WorkspaceId} 字符串（与桌面端同一套 ID）， 值记录该绑定的项目目录与 展示名。
 * </p>
 *
 * @param activeWorkspaceId 当前激活的工作区 ID（必须是 {@code workspaces} 的键之一）
 * @param workspaces 会话绑定的工作区集合（workspaceId -> 绑定信息）
 */
public record ChatWorkspaceBindings(String activeWorkspaceId, Map<String, WorkspaceBinding> workspaces) {

	/**
	 * @param activeWorkspaceId 激活工作区 ID 非空且必须已绑定（属于 {@code workspaces} 的键）
	 * @param workspaces 绑定工作区集合非空（至少绑定一个项目才能切换）
	 */
	public ChatWorkspaceBindings {
		if (activeWorkspaceId == null || activeWorkspaceId.isBlank()) {
			throw new IllegalArgumentException("activeWorkspaceId 不能为空");
		}
		if (workspaces == null || workspaces.isEmpty()) {
			throw new IllegalArgumentException("至少绑定一个工作区才能切换");
		}
		if (!workspaces.containsKey(activeWorkspaceId)) {
			throw new IllegalArgumentException("activeWorkspaceId 必须属于已绑定工作区: " + activeWorkspaceId);
		}
	}

	/**
	 * 查询指定工作区绑定的目录（未绑定时返回 {@link Optional#empty()}）。
	 * @param workspaceId 工作区 ID
	 * @return 该工作区绑定的项目目录
	 */
	public Optional<String> directoryOf(String workspaceId) {
		return Optional.ofNullable(workspaces.get(workspaceId)).map(WorkspaceBinding::directory);
	}

	/**
	 * 查询指定工作区绑定的展示名（未绑定时返回 {@link Optional#empty()}）。
	 * @param workspaceId 工作区 ID
	 * @return 该工作区绑定的展示名
	 */
	public Optional<String> nameOf(String workspaceId) {
		return Optional.ofNullable(workspaces.get(workspaceId)).map(WorkspaceBinding::name);
	}

	/**
	 * 单个工作区的绑定信息。
	 *
	 * @param directory 项目目录绝对路径（决定文件操作范围，安全边界）
	 * @param name 工作区展示名（按钮/卡片展示用，比绝对路径友好）
	 */
	public record WorkspaceBinding(String directory, String name) {

		public WorkspaceBinding {
			if (directory == null || directory.isBlank()) {
				throw new IllegalArgumentException("directory 不能为空");
			}
			if (name == null || name.isBlank()) {
				throw new IllegalArgumentException("name 不能为空");
			}
		}
	}

}
