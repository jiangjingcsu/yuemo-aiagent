package com.yuemo.ai.chat.domain.enums;

/**
 * 记忆类型枚举 — 9 种类型，每种携带中文描述与默认重要性权重。
 * <p>
 * 会话历史类（SESSION_SUMMARY / SESSION_INSIGHT）不参与自动召回，仅 Agent 主动查询。
 * </p>
 * <p>
 * 约定类记忆（编码规范、命名约定等）统一归入 {@link #PROJECT_DECISION}，不再单独设 PROJECT_CONVENTION 类型。
 * </p>
 */
public enum MemoryType {

	/** 用户画像：关于用户身份、背景、角色等稳定属性 */
	USER_PROFILE(0.9f, false, "用户画像", "关于用户身份、背景、角色等稳定属性"),
	/** 用户偏好：关于用户喜好的倾向、使用习惯、沟通风格等 */
	USER_PREFERENCE(0.9f, false, "用户偏好", "关于用户喜好的倾向、使用习惯、沟通风格等"),
	/** 用户反馈：用户对结果的评价、纠正、建议等反馈信息 */
	USER_FEEDBACK(0.8f, false, "用户反馈", "用户对结果的评价、纠正、建议等反馈信息"),
	/** 项目决策：项目相关的编码规范、命名约定、架构选型等约定类结论 */
	PROJECT_DECISION(0.8f, false, "项目决策", "项目相关的编码规范、命名约定、架构选型等约定类结论"),
	/** 项目坑点：项目踩过的坑、注意事项、已知限制等教训 */
	PROJECT_PITFALL(0.7f, false, "踩坑经验", "项目踩过的坑、注意事项、已知限制等教训"),
	/** 项目业务规则：项目涉及的领域业务规则与约束 */
	PROJECT_BUSINESS_RULE(0.8f, false, "业务规则", "项目涉及的领域业务规则与约束"),
	/** 会话摘要：会话内容的压缩摘要（会话历史类，不参与自动召回） */
	SESSION_SUMMARY(0.4f, true, "会话摘要", "会话内容的压缩摘要（会话历史类，不参与自动召回）"),
	/** 会话洞察：从会话中提炼的洞察与思考（会话历史类，不参与自动召回） */
	SESSION_INSIGHT(0.5f, true, "会话洞察", "从会话中提炼的洞察与思考（会话历史类，不参与自动召回）"),
	/** 参考资料：可复用的文档片段、代码示例等参考资料 */
	REFERENCE(0.6f, false, "参考", "可复用的文档片段、代码示例等参考资料");

	private final float defaultImportance;

	private final boolean sessionType;

	private final String label;

	private final String desc;

	MemoryType(float defaultImportance, boolean sessionType, String label, String desc) {
		this.defaultImportance = defaultImportance;
		this.sessionType = sessionType;
		this.label = label;
		this.desc = desc;
	}

	/** 默认重要性（0.0~1.0，值越高越不容易被淘汰） */
	public float defaultImportance() {
		return defaultImportance;
	}

	/** 是否为会话历史类记忆（不参与自动召回） */
	public boolean isSessionType() {
		return sessionType;
	}

	/** 短名称（展示标签，如「用户画像」） */
	public String label() {
		return label;
	}

	/** 中文描述（释明该类型的含义，供前端/API 展示用途） */
	public String desc() {
		return desc;
	}

}
