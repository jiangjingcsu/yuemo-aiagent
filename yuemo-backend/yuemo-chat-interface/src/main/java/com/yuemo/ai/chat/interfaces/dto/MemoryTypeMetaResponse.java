package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * 记忆类型元数据响应 DTO —— 类型的「短名 + 中文描述 + 默认重要性 + 是否会话历史类」。
 * <p>
 * 作为类型文案的<b>后端唯一权威</b>下发，前端据此构建展示映射，避免前后端各维护一份标签。
 * </p>
 *
 * @param name 类型枚举名（如 USER_PROFILE）
 * @param label 短名（展示标签，如「用户画像」）
 * @param desc 中文描述（释明该类型含义）
 * @param defaultImportance 默认重要性（0.0~1.0）
 * @param sessionType 是否为会话历史类（不参与自动召回）
 */
public record MemoryTypeMetaResponse(String name, String label, String desc, float defaultImportance,
		boolean sessionType) {

	/** 从领域枚举转换 */
	public static MemoryTypeMetaResponse from(MemoryType type) {
		return new MemoryTypeMetaResponse(type.name(), type.label(), type.desc(), type.defaultImportance(),
				type.isSessionType());
	}
}