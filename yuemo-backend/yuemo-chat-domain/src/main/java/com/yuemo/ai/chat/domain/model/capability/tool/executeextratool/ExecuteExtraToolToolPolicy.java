package com.yuemo.ai.chat.domain.model.capability.tool.executeextratool;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * ExecuteExtraTool 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 ExecuteExtraTool 的领域决策规则：目标工具名非空校验。校验通过后返回
 * {@link ExecuteExtraToolDecision.ExecuteTool}，真正的中转执行（查注册中心 + 委托目标 callback）由
 * infrastructure 层的 {@code ExecuteExtraToolToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：无文件路径/命令参数，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>不依赖 workspace</b>：中转执行仅查注册中心并委托目标工具，目标工具自身的路径安全校验由其内部策略负责，
 * 本策略无需 workspace 注入检查。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"toolName 非空?"}
 *     B -- 否 --> R1["Reject(目标工具名不能为空)"]
 *     B -- 是 --> D["ExecuteTool(toolName, params)"]
 * ```
 * @formatter:on
 */
public class ExecuteExtraToolToolPolicy implements ToolPolicy<ExecuteExtraToolInput, ExecuteExtraToolDecision> {

	/**
	 * 领域决策：目标工具名非空校验。
	 * <p>
	 * 不做任何 IO 操作。目标工具的查找与执行由 infrastructure/registry 层处理。
	 * </p>
	 * @param tool 工具聚合根（当前 ExecuteExtraTool 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link ExecuteExtraToolDecision.ExecuteTool}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<ExecuteExtraToolInput> req) {
		ExecuteExtraToolInput in = req.input();
		if (in == null || in.tool_name() == null || in.tool_name().isBlank()) {
			return new Reject("错误: 目标工具名不能为空，请先用 " + ToolType.SEARCH_EXTRA_TOOLS.toolName() + " 发现工具");
		}
		return new ExecuteExtraToolDecision.ExecuteTool(in.tool_name(), in.params());
	}

}