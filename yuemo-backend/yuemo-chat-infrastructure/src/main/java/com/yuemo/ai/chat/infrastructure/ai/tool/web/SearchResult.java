package com.yuemo.ai.chat.infrastructure.ai.tool.web;

/**
 * 网络搜索结果条目（统一格式，屏蔽不同 provider 的响应差异）。
 * <p>
 * 由各 {@link WebSearchProvider} 实现将 mega 聚合/博查/SearXNG 等不同来源的原始响应映射为此 record， 供
 * {@code WebSearchTool} 统一拼接为 LLM 友好的文本输出。
 * </p>
 *
 * @param title 结果标题
 * @param url 结果链接
 * @param snippet 搜索引擎返回的简短片段
 * @param content 更详细的内容摘要（可为空；博查的 summary 字段，其他 provider 无此字段）
 * @param rank 1-based 序号（可空；mega 聚合后提供，bocha/searxng 不传时为 null）
 */
public record SearchResult(String title, String url, String snippet, String content, Integer rank) {

	/**
	 * 兼容旧调用方的构造器（不传 rank，默认 null）。
	 * <p>
	 * ponytail: bocha/searxng 不需要 rank，提供 4 参构造器避免逐个改动既有 provider。
	 * </p>
	 */
	public SearchResult(String title, String url, String snippet, String content) {
		this(title, url, snippet, content, null);
	}

}
