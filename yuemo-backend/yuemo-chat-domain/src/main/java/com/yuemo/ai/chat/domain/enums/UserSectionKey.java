package com.yuemo.ai.chat.domain.enums;

/**
 * USER 通道提示词段落标识枚举。
 *
 * <p>
 * 承载归 {@link PromptChannel#USER} 的多变内容段（Agent 列表、项目规则、Yuemo.md、Skill 名单、环境信息等）， 各段按整百
 * {@code order} 独立编排，Assembler 按 {@link #order()} 升序遍历产出段落合并为一条独立 user 消息 （置于 system
 * 消息之后、对话历史之前）。环境段 order 最大，自然拼接在最末。
 * </p>
 *
 * <p>
 * 通道归属由枚举类型物理决定：本枚举恒为 USER，无需额外的 Provider 通道声明。本枚举常量名与拆分前一致， 前端展示 key 不受影响。
 * </p>
 */
public enum UserSectionKey implements SectionKey {

	/** 可作子 Agent 的列表（USER 通道，order 最小，位于 user 消息最前） */
	AGENTS("agents", "Agent 列表", 100),

	/** 项目规则文件段落（rules 目录 + 外部兼容规则；USER 通道） */
	RULES("rules", "规则文件", 200),

	/** Yuemo.md 项目根指令段落（含外部兼容根指令 CLAUDE.md/AGENTS.md；USER 通道） */
	YUEMO_MD("yuemo_md", "Yuemo.md", 300),

	/** 可用 Skill 列表（USER 通道，与 rules/Yuemo.md 并入同一条用户消息） */
	SKILLS("skills", "Skill 列表", 400),

	/** 记忆使用说明（USER 通道，稳定前缀段：记忆内容变动不影响本段缓存，指令常驻让模型始终知晓记忆能力） */
	MEMORY("memory", "记忆使用说明", 450),

	/** 记忆索引（USER 通道，全量 ACTIVE 记忆索引，按创建时间升序 + 绝对日期，保证确定性以命中 KV 缓存） */
	MEMORY_INDEX("memory_index", "记忆索引", 460),

	/** 环境信息 */
	ENVIRONMENT("environment", "环境信息", 500),

	/** 压缩后注入的历史摘要说明 */
	COMPACTION_NOTE("compaction_note", "历史摘要说明", 600);

	private final String code;

	private final String desc;

	private final int order;

	UserSectionKey(String code, String desc, int order) {
		this.code = code;
		this.desc = desc;
		this.order = order;
	}

	@Override
	public String code() {
		return code;
	}

	@Override
	public String desc() {
		return desc;
	}

	@Override
	public int order() {
		return order;
	}

}