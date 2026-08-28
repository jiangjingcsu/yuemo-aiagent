package com.yuemo.ai.chat.domain.enums;

/**
 * 提示词段落通道枚举 —— 标识段落属于 system 还是 user 消息。
 * <p>
 * 统一构建机制下，Assembler 按通道分区组装：全量收集所有 {@code PromptSectionProvider} 并按本枚举分区， Provider
 * 依据上下文自行判断是否产出（返回空列表即不产出该段）。
 * </p>
 *
 * <ul>
 * <li>{@link #SYSTEM} — 系统提示词通道。稳定/配置段（安全红线、会话规范、输出格式等），非空段合并为单条 system 消息。</li>
 * <li>{@link #USER} — 用户消息通道。多变内容（项目规则、Yuemo.md、Skill 名单、环境信息等），非空段合并为一条 独立 user 消息（各段按
 * {@link SectionKey#order()} 排序）。</li>
 * </ul>
 */
public enum PromptChannel {

	/** 系统提示词通道 */
	SYSTEM,

	/** 用户消息通道 */
	USER;

}