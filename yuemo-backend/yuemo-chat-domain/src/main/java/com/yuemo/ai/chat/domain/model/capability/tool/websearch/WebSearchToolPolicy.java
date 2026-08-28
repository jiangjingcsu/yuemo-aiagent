package com.yuemo.ai.chat.domain.model.capability.tool.websearch;

import java.util.Set;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * WebSearch 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 WebSearch 的领域决策规则：query 非空检查、count 范围校验、freshness 格式校验。 返回
 * {@link WebSearchDecision}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的 HTTP 搜索调用由
 * infrastructure 层的 {@code WebSearchToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层不做 IO 操作（不调用搜索 provider、不读配置默认值）。 provider 选择与配置读取由
 * executor 处理，保持 domain 层纯净与可独立单元测试。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"query 非空?"}
 *     B -- 否 --> R1["Reject(query 不能为空)"]
 *     B -- 是 --> C{"count 范围合法?"}
 *     C -- 否 --> R2["Reject(count 范围错误)"]
 *     C -- 是 --> D{"freshness 格式合法?"}
 *     D -- 否 --> R3["Reject(freshness 非法值)"]
 *     D -- 是 --> E["SearchWeb(query, count, freshness)"]
 * ```
 * @formatter:on
 */
public class WebSearchToolPolicy implements ToolPolicy<WebSearchInput, WebSearchDecision> {

	/** count 最小值（与 inputschema.json minimum 对齐） */
	private static final int COUNT_MIN = 1;

	/** count 最大值（与 inputschema.json maximum 对齐） */
	private static final int COUNT_MAX = 20;

	/**
	 * freshness 允许值集合（参考 Bing API 习惯用小写）。
	 * <p>
	 * ponytail: 当前 provider 接口不支持 freshness，此集合仅做格式校验。 provider 升级支持时效过滤时，
	 * 此处无需改动，executor 直接透传给 provider 即可。
	 * </p>
	 */
	private static final Set<String> FRESHNESS_ALLOWED = Set.of("day", "week", "month", "year");

	/**
	 * WebSearch 的权限匹配输入为 query，供 PermissionRule.matchesPattern 匹配搜索词模式。
	 */
	@Override
	public String extractPermissionInput(WebSearchInput input) {
		return input == null ? null : input.query();
	}

	/**
	 * 领域决策：参数校验（纯逻辑，无 IO）。
	 * <p>
	 * 不做任何 IO 操作（不调用搜索 provider、不读配置默认值）。count 默认值兜底由 executor 处理（决策阶段 count 为 null 时透传
	 * 0，executor 用配置 defaultCount 覆盖）。
	 * </p>
	 * @param tool 工具聚合根（当前 WebSearch 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link WebSearchDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<WebSearchInput> req) {
		WebSearchInput in = req.input();

		// 1. query 非空检查（inputschema.json 声明 query 为 required）
		if (in.query() == null || in.query().isBlank()) {
			return new Reject("错误: query 参数不能为空");
		}

		// 2. count 范围校验（null 透传，executor 用配置 defaultCount 兜底；有值时校验 1-20）
		if (in.count() != null && (in.count() < COUNT_MIN || in.count() > COUNT_MAX)) {
			return new Reject("错误: count 必须在 " + COUNT_MIN + "-" + COUNT_MAX + " 之间: " + in.count());
		}

		// 3. freshness 格式校验（null/空白不限制；有值时必须在允许集合内）
		if (in.freshness() != null && !in.freshness().isBlank()
				&& !FRESHNESS_ALLOWED.contains(in.freshness().toLowerCase())) {
			return new Reject("错误: freshness 非法值: " + in.freshness() + "，允许: " + FRESHNESS_ALLOWED);
		}

		// 4. 透传 freshness 原值（小写归一化），count null 用 0 占位由 executor 兜底
		int count = in.count() != null ? in.count() : 0;
		String freshness = in.freshness() != null && !in.freshness().isBlank() ? in.freshness().toLowerCase() : null;
		return new WebSearchDecision.SearchWeb(in.query(), count, freshness);
	}

}
