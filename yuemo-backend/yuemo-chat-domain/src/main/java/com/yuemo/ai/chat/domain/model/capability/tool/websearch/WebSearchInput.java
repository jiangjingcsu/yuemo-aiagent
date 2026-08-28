package com.yuemo.ai.chat.domain.model.capability.tool.websearch;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * WebSearch 工具输入参数。
 *
 * @param query 搜索查询词（必填，自然语言或关键词均可）
 * @param count 返回结果数（可选，默认用配置项 {@code yuemo.tools.web.search.default-count}；范围 1-20）
 * @param freshness 时效性过滤（可选，允许值：{@code day}/{@code week}/{@code month}/{@code year}；
 * null/空白表示不限制时效）。
 * <p>
 * ponytail: 当前 {@code tools/WebSearch/inputschema.json} 未将 freshness 暴露给 LLM，LLM 不会传入此字段，
 * 反序列化后恒为 null。保留字段供未来 schema 扩展（如博查 API 升级支持时效过滤时直接启用）， 当前由 {@link WebSearchToolPolicy}
 * 做格式校验、{@code WebSearchToolExecutor} 不实际使用。
 * </p>
 */
public record WebSearchInput(String query, Integer count, String freshness) implements ToolInput {

}
