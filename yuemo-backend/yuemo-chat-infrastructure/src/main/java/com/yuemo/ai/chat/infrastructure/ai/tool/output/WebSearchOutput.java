package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.SearchResult;

/**
 * WebSearch 工具结构化输出（前端时间线渲染用）。
 * <p>
 * 经 SSE 推送到前端 ToolPart.state.structured 字段。前端按 {@code kind="websearch"} 判别，展示搜索结果列表。
 * provider 字段为 {@link WebSearchProviderType} 枚举，Jackson 序列化时通过 {@code @JsonValue} 输出 code
 * 字符串 （如 {@code "bocha"}/{@code "searxng"}/{@code "mega"}），前端类型不变。
 * </p>
 *
 * @param query 搜索查询词
 * @param provider 搜索引擎提供方（反映三层降级链路实际命中层）
 * @param results 搜索结果列表
 */
@JsonTypeName(ToolOutput.WEBSEARCH)
public record WebSearchOutput(String query, WebSearchProviderType provider,
		List<SearchResult> results) implements ToolOutput {
}
