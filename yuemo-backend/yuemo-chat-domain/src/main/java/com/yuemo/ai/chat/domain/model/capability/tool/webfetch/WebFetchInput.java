package com.yuemo.ai.chat.domain.model.capability.tool.webfetch;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * WebFetch 工具输入参数。
 *
 * @param url 要抓取的 URL（必填，必须包含 http:// 或 https:// 协议前缀）
 * @param format 输出格式：{@code markdown}（默认）、{@code text}、{@code html}
 * @param timeout 单次请求超时（毫秒，可选；null 用配置项 {@code yuemo.tools.web.fetch.timeout-ms}）。
 * <p>
 * ponytail: 当前 {@code tools/WebFetch/inputschema.json} 未将 timeout 暴露给 LLM，LLM 不会传入此字段，
 * 反序列化后恒为 null。保留字段供未来 schema 扩展（如 LLM 按目标站点响应速度自适应超时）， 当前由 {@link WebFetchToolPolicy}
 * 做格式校验、{@code WebFetchToolExecutor} 在非 null 时覆盖配置默认值。
 * </p>
 * @param filter 内容过滤策略（可选）：{@code none}（默认，不过滤）、{@code pruning}（启发式 DOM 剪枝，零
 * LLM）、{@code bm25}（按 query 相关性过滤）。缺省由配置
 * {@code yuemo.tools.web.fetch.filter.default-strategy} 兜底。format=html 时忽略。
 * @param query 过滤查询词（可选）：仅 filter=bm25 时生效，用于相关性过滤；缺失时用页面元数据（title/h1/meta 等）兜底。
 */
public record WebFetchInput(String url, String format, Integer timeout, String filter,
		String query) implements ToolInput {

}
