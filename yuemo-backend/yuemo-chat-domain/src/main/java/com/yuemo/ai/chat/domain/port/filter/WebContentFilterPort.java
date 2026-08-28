package com.yuemo.ai.chat.domain.port.filter;

import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;

/**
 * WebFetch 内容过滤端口（入口瘦身，对齐 crawl4ai RelevantContentFilter 抽象）。
 * <p>
 * 输入原始 HTML，输出过滤后的 HTML（可再次走 htmlToMarkdown/extractText）。 实现必须保持输出块的文档顺序，且
 * 不引入任何外部框架依赖（Jsoup 仅在 infrastructure 层实现内部使用）。
 * </p>
 *
 * <p>
 * 与上下文压缩的关系：本端口是「入口过滤」——在抓取结果进入 LLM 上下文之前先做相关性/密度过滤，减少噪声 token； {@code CompactionEngine}
 * 是「出口压缩」——在内容已进入上下文后兜底。两者互补，互不修改对方行为。
 * </p>
 */
public interface WebContentFilterPort {

	/** 过滤策略名（pruning / bm25），供日志与输出标记使用 */
	String name();

	/**
	 * 过滤 HTML。
	 * @param html 原始 HTML 文本
	 * @param query 用户查询词（可为 null/空白；bm25 策略在缺失时用页面元数据兜底）
	 * @param cfg 过滤配置（阈值等，来自 {@link ToolConfigPort.Web.Fetch.Filter}）
	 * @return 过滤后的 HTML 文本；过滤后为空时返回空串（由调用方决定回退原文）
	 */
	String filter(String html, String query, ToolConfigPort.Web.Fetch.Filter cfg);

}
