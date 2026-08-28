package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.PromptChannel;

/**
 * 用户消息分段容器 —— ChatContext 5 个内部组件之一。
 * <p>
 * 与 {@link SystemPromptStore} 平行的用户通道容器：持有 {@link PromptChannel#USER} 通道的
 * {@link PromptSection} 列表（项目规则 rules/Yuemo.md 每个文件一段 + 环境信息段），turn 级固定（由
 * {@link ChatContext#create} 内建，每次 turn 重建注入）。
 * </p>
 * <p>
 * <b>职责</b>：持有 USER 通道 {@link PromptSection} 列表，提供拼接后的完整 user 消息文本（{@link #combinedText()}），
 * 供 {@link ChatContext#contextMessages()} 作为独立 USER 消息插入于 system 之后、对话历史之前（对齐 Claude Code 抽离
 * CLAUDE.md / rules 为独立指令消息的做法）。
 * </p>
 * <p>
 * <b>线程安全</b>：{@code volatile} 不可变快照模式（与 {@link SystemPromptStore} 对齐），单写多读场景下无需锁。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Assembler
 *     participant UPS as UserPromptStore
 *
 *     Assembler->>UPS: initialize(sections)
 *     Note over UPS: sections 整体替换
 *
 *     Assembler->>UPS: sections()
 *     UPS-->>Assembler: List&lt;PromptSection&gt;
 *
 *     ChatContext->>UPS: combinedText()
 *     UPS-->>ChatContext: 各段 \\n\\n 拼接（环境段排最末）
 * ```
 * @formatter:on
 */
final class UserPromptStore {

	/** 用户通道分段列表（不可变快照，已按 {@code SectionKey.order} 排序，环境段在末尾） */
	private volatile List<PromptSection> sections = List.of();

	/**
	 * 初始化（Assembler 每次 turn 调用）。
	 * @param sections 用户通道分段列表，null 视为空列表
	 */
	public void initialize(List<PromptSection> sections) {
		this.sections = sections != null ? List.copyOf(sections) : List.of();
	}

	/**
	 * 返回当前用户通道分段（不可变快照）。
	 * @return 不可变视图
	 */
	public List<PromptSection> sections() {
		return sections;
	}

	/**
	 * 是否无任何用户通道分段。
	 * @return true 表示无分段
	 */
	public boolean isEmpty() {
		return sections.isEmpty();
	}

	/**
	 * 拼接完整 user 消息文本：各段文本按 {@code \n\n} 连接。
	 * <p>
	 * 无用户段时返回空串（调用方据此跳过插入）。环境段因 order 排最末，自然拼接于 rules/Yuemo.md 之后。
	 * </p>
	 * @return user 消息文本，可能为空串
	 */
	public String combinedText() {
		if (sections.isEmpty()) {
			return "";
		}
		return sections.stream().map(PromptSection::text).collect(Collectors.joining("\n\n"));
	}

}