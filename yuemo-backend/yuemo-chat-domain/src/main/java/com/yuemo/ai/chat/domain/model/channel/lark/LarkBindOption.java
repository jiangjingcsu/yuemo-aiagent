package com.yuemo.ai.chat.domain.model.channel.lark;

/**
 * 飞书项目绑定引导卡片的按钮选项（领域值对象）。
 * <p>
 * 未绑定项目时，引导卡片为每个可选 workspace 渲染一个按钮，用户点击后回调携带 {@link #workspaceId} 完成绑定。按钮展示名取 workspace
 * 名称（比绝对路径更友好）。
 * </p>
 *
 * @param workspaceId 工作区 ID（按钮回调 value，用于定位要绑定的项目）
 * @param name 工作区名称（按钮展示文本）
 */
public record LarkBindOption(String workspaceId, String name) {

	public LarkBindOption {
		if (workspaceId == null || workspaceId.isBlank()) {
			throw new IllegalArgumentException("workspaceId 不能为空");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("name 不能为空");
		}
	}

}
