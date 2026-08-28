package com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * ExitPlanMode 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 ExitPlanMode 的领域决策规则：workspace 注入检查 + plan 内容非空检查。 返回
 * {@link ExitPlanModeDecision.ExitPlan}（携带 plan 内容与 planFile）或 {@link Reject}（携带拒绝原因）。
 * 真正的用户询问、PermissionMode 恢复与 plan 文件写入 IO 由 infrastructure 层的
 * {@code ExitPlanModeToolExecutor} 经
 * {@link com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks#onExitPlan()} 回调 application 层执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：planFile 非 LLM 输入的命令/路径模式匹配对象，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：sessionId 不再由 ToolContext 透传-- 由 application 层 callbacks 实现自查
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
 *     B -- 是 --> C{"plan 非空?"}
 *     C -- 否 --> R2["Reject(plan 内容不能为空)"]
 *     C -- 是 --> D["ExitPlan(plan, planFile)"]
 * ```
 * @formatter:on
 */
public class ExitPlanModeToolPolicy implements ToolPolicy<ExitPlanModeInput, ExitPlanModeDecision> {

	/**
	 * 领域决策：workspace 注入检查 + plan 内容非空检查。
	 * <p>
	 * 不做任何 IO 操作（不弹询问、不切换 PermissionMode、不写文件）。真正的用户询问、PermissionMode 恢复与 plan 文件写入由
	 * executor 经 {@code callbacks.onExitPlan()} 回调 application 层执行。
	 * </p>
	 * @param tool 工具聚合根（当前 ExitPlanMode 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link ExitPlanModeDecision.ExitPlan}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<ExitPlanModeInput> req) {
		// workspace 注入检查（PermissionMode 恢复 + plan 路径解析均需 workspace.cwd）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}
		// plan 内容非空检查（执行器需将 plan 写入文件）
		if (req.input().plan() == null || req.input().plan().isBlank()) {
			return new Reject("plan 内容不能为空");
		}
		// sessionId 不再由 ToolContext 透传--由 application 层 callbacks.onExitPlan 实现自查 session
		return new ExitPlanModeDecision.ExitPlan(req.input().plan(), req.input().planFile());
	}

}
