package com.yuemo.ai.chat.domain.model.capability.tool.planenter;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * PlanEnter 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 PlanEnter 的领域决策规则：workspace 注入检查。 返回
 * {@link PlanEnterDecision.EnterPlan}（允许执行）或 {@link Reject}（携带拒绝原因）。 真正的用户询问与 Agent 切换 IO
 * 由 infrastructure 层的 {@code PlanEnterToolExecutor} 经
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onEnterPlan()} 回调 application 层执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：无文件路径/命令参数，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：sessionId 不再由 ToolContext 透传—— 由 application 层 callbacks 实现自查
 * Session 聚合根，对齐 "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> D["EnterPlan()"]
 * ```
 * @formatter:on
 */
public class PlanEnterToolPolicy implements ToolPolicy<PlanEnterInput, PlanEnterDecision> {

	/**
	 * 领域决策：workspace 注入检查。
	 * <p>
	 * 不做任何 IO 操作（不弹询问、不切换 Agent）。真正的用户询问与 Agent 切换由 executor 经
	 * {@code callbacks.onEnterPlan()} 回调 application 层执行。
	 * </p>
	 * @param tool 工具聚合根（当前 PlanEnter 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link PlanEnterDecision.EnterPlan}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<PlanEnterInput> req) {
		// workspace 注入检查（进入 plan 模式及后续执行需要 workspace.id 与 cwd）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}
		// sessionId 不再由 ToolContext 透传——application 层 callbacks.onEnterPlan 实现自查
		// session
		return new PlanEnterDecision.EnterPlan();
	}

}
