package com.yuemo.ai.chat.domain.model.capability.tool.searchextratools;

import com.yuemo.ai.chat.domain.constants.HiddenToolsConstants;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * SearchExtraTools 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 SearchExtraTools 的领域决策规则：查询串非空校验。校验通过后返回
 * {@link SearchExtraToolsDecision.SearchTools}，真正的工具发现 IO 由 infrastructure 层的
 * {@code SearchExtraToolsToolExecutor} 经 {@code ToolRegistry} 执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：无文件路径/命令参数，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>不依赖 workspace</b>：工具发现仅查注册中心，不涉及文件系统，无需 workspace 注入检查。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"query 非空?"}
 *     B -- 否 --> R1["Reject(查询串不能为空)"]
 *     B -- 是 --> D["SearchTools(rawQuery)"]
 * ```
 * @formatter:on
 */
public class SearchExtraToolsToolPolicy implements ToolPolicy<SearchExtraToolsInput, SearchExtraToolsDecision> {

	/**
	 * 领域决策：查询串非空校验。
	 * <p>
	 * 不做任何 IO 操作。工具发现由 application/registry 层执行，本策略仅做参数有效性校验。
	 * </p>
	 * @param tool 工具聚合根（当前 SearchExtraTools 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link SearchExtraToolsDecision.SearchTools}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<SearchExtraToolsInput> req) {
		SearchExtraToolsInput in = req.input();
		if (in == null || in.query() == null || in.query().isBlank()) {
			return new Reject("错误: 查询串不能为空，请使用 " + HiddenToolsConstants.SELECT_PREFIX + "name1,name2,... 格式");
		}
		return new SearchExtraToolsDecision.SearchTools(in.query());
	}

}