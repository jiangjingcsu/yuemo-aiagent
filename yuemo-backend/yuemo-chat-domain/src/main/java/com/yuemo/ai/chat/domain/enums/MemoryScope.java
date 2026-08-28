package com.yuemo.ai.chat.domain.enums;

/**
 * 记忆作用域枚举 — 3 种作用域。
 */
public enum MemoryScope {

	/** 全局级：跨项目通用的用户画像与偏好 */
	GLOBAL,

	/** 项目级：与特定项目路径绑定的决策、约定、陷阱 */
	PROJECT,

	/** 会话级：与特定会话绑定的对话摘要与洞察 */
	SESSION

}
