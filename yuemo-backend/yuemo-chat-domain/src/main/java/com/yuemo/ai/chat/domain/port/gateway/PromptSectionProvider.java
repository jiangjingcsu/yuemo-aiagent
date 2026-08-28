package com.yuemo.ai.chat.domain.port.gateway;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;

/**
 * 提示词段落提供者端口（统一接口，替代 {@link SystemPromptSectionProvider} 与
 * {@link RulesUserMessageProvider}）。
 * <p>
 * 每个实现类通过 {@link #sectionKey()} 声明段落标识（SYSTEM/USER 双枚举实现之一）。段落归属通道由 sectionKey 的
 * 枚举类型物理决定（不再需要独立的 {@code channel()} 声明），Assembler 统一收集后按 key 推导的通道分区。
 * </p>
 *
 * <p>
 * <b>通道语义</b>：
 * </p>
 * <ul>
 * <li>{@code SystemSectionKey} — 系统提示词段落。Assembler 全量调用所有 Provider，仅保留 {@link #provide}
 * 返回非空的段，合并为单条 system 消息。</li>
 * <li>{@code UserSectionKey} — 用户消息段落。Assembler 全量调用所有 Provider，仅保留非空的段。每个 section 产出为独立
 * user 消息，按 {@link SectionKey#order()} 排序后插入 system 消息之后、对话历史之前。</li>
 * </ul>
 *
 * <p>
 * <b>返回多段</b>：{@link #provide} 返回 {@link List}（可为空列表），兼容单段（system/环境）与多段 （rules/Yuemo.md
 * 每个文件一段）两种形态——单段 Provider 返回单元素列表，多文件规则 Provider 返回多元素列表。
 * </p>
 *
 * <p>
 * <b>格式规范</b>：各段文本最终由 {@code ChatContextMessageConverter} 按通道分区拼装，因此每个实现类
 * <b>必须自行控制本段格式</b>，确保合并后整体风格统一：
 * </p>
 * <ul>
 * <li><b>顶级标题</b>：以 {@code # 中文标题\n\n} 开头（H1 + 标题后必空一行）。 约定俗成的英文标题（如
 * {@code # Environment}）保留英文。</li>
 * <li><b>结尾换行</b>：段文本<b>结尾不带</b> {@code \n}——让上层 join 自然分隔。</li>
 * </ul>
 */
public interface PromptSectionProvider {

	/**
	 * 本 Provider 产出的段落标识。
	 * <p>
	 * <b>产出判定</b>：Provider 依据 {@link SystemPromptContext} 自行判断是否产出本段——上下文无相关内容时
	 * {@link #provide} 返回空列表即表示不产出该段，Assembler 不做任何段级过滤（不再有 SystemPromptProfile 声明式管理）。
	 * </p>
	 * <p>
	 * <b>通道归属</b>：由返回的 {@code SectionKey} 实现类型推导（{@link SectionKey#channel()}），Provider
	 * 不再 单独声明 channel。
	 * </p>
	 * @return 段落标识（SYSTEM/USER 双枚举实现之一）
	 */
	SectionKey sectionKey();

	/**
	 * 拼装本段提示词，返回 0..N 段。
	 * @param ctx 拼装上下文（含 workspace、agent、subagentDepth、toolMode 等）
	 * @return 段落值对象列表；当前上下文无内容可产出时返回空列表（不可返回 null）
	 */
	List<PromptSection> provide(SystemPromptContext ctx);

}