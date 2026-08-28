package com.yuemo.ai.chat.domain.model.memory;

import java.util.regex.Pattern;

/**
 * 记忆提示词过滤工具 —— 判定一段输入是否「无信息量、不值得做记忆提取/召回」。
 * <p>
 * 对齐 hermes 的 {@code is_trivial_prompt}：问候/确认/命令等输入不携带语义信号， 跳过记忆提取与向量召回， 既节省一次
 * LLM/embedding 往返，也避免把寒暄误当成受检事实沉淀进记忆库。 提取侧的「超长跳过」（由 MemoryExtractionCoordinator
 * 负责）与本工具互补 —— 本工具拦「过短/寒暄」。
 * </p>
 * <p>
 * 判定规则（任一命中即视为 trivial）：
 * <ul>
 * <li>null / 空 / 纯空白</li>
 * <li>以命令前缀（{@code /}）开头（斜杠命令等系统指令）</li>
 * <li>命中常见寒暄 / 确认词（中文 + 英文），允许尾随标点与空格</li>
 * </ul>
 * </p>
 */
public final class MemoryPromptFilters {

	private MemoryPromptFilters() {
	}

	/** 寒暄/确认词匹配（锚定开头，可选尾随标点空格）—— 仅命中独立词，不以子串误伤 */
	private static final Pattern TRIVIAL_RE = Pattern
		.compile(
				"^(好的?|好嘛|嗯+|谢谢|谢谢你|谢谢了|继续|继续吧|没问题|可以|可以的|是的|是的哦|对|对的|收到|收到啦|" + "明白|知道了|哦(?:好的?|了)?|喔|了解|emmm|额"
						+ "|yes|yeah|yep|y|n|no|nope|nah|ok|okay|sure|thanks|thank you|hi|hey|hello|yo|sup|"
						+ "continue|go ahead|do it|proceed|got it|cool|nice|great|done|next|lgtm|k)"
						+ "[\\s!?.,:;~\u2018\u2019\u201c\u201d\u2014\u2013\u2026()\\[\\]{}<>]*$",
				Pattern.CASE_INSENSITIVE);

	/**
	 * 判断输入是否无信息量、不值得做记忆提取/召回。
	 * @param text 输入文本，可为 null
	 * @return true 表示应跳过记忆处理
	 */
	public static boolean isTrivial(String text) {
		if (text == null) {
			return true;
		}
		String stripped = text.strip();
		if (stripped.isEmpty()) {
			return true;
		}
		if (stripped.startsWith("/")) {
			return true;
		}
		return TRIVIAL_RE.matcher(stripped).matches();
	}

}