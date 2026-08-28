package com.yuemo.ai.chat.domain.model.channel.lark;

/**
 * 飞书切换卡片上的会话按钮选项（领域值对象）。
 * <p>
 * 切换卡片下区（会话区块）为当前激活工作区下的每个会话渲染一个按钮，用户点击后回调携带 {@link #sessionId}
 * 完成会话切换（改变当前用户在当前工作区下绑定的会话）。
 * </p>
 *
 * @param sessionId 会话 ID（按钮回调 value，用于定位要切换到的会话）
 * @param name 会话展示名（按钮展示文本，标题为空时用占位名）
 */
public record LarkSessionOption(String sessionId, String name) {

	public LarkSessionOption {
		if (sessionId == null || sessionId.isBlank()) {
			throw new IllegalArgumentException("sessionId 不能为空");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("name 不能为空");
		}
	}

}
