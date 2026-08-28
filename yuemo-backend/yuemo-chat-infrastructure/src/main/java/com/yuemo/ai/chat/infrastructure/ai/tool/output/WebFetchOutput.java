package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * WebFetch 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="webfetch"} 判别，展示抓取元信息（result
 * 字符串已包含抓取内容）。
 * </p>
 *
 * @param url 抓取的 URL
 * @param format 输出格式（markdown/text/html）
 * @param contentType HTTP 响应 Content-Type
 * @param length 结果字符数
 * @param filter 实际生效的内容过滤策略（none/pruning/bm25），供前端展示过滤标记
 */
@JsonTypeName(ToolOutput.WEBFETCH)
public record WebFetchOutput(String url, String format, String contentType, int length,
		String filter) implements ToolOutput {
}
