package com.yuemo.ai.chat.infrastructure.ai.tool.executor.planenter;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.planenter.PlanEnterDecision;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * PlanEnter 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link PlanEnterDecision.EnterPlan}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.planenter.PlanEnterToolPolicy}
 * 决策产生），执行：通过 {@code ctx.callbacks().onEnterPlan(toolCallId)} 回调 application 层， application 层内部切换
 * PermissionMode 到 PLAN + 通知 ChatContext。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做回调委托与结果格式化，不接触任何领域 ID（sessionId/turnId/stepId）。 对齐
 * "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则——所有领域 ID 由 application 层 {@code OrchestratorStreamCallbacks}
 * 从 session 聚合根自查。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["execute(EnterPlan, ctx)"] --> B["ctx.callbacks().onEnterPlan(toolCallId)"]
 *     B -->|ALLOW| C["返回 已进入 plan 模式"]
 *     B -->|DENY| D["返回 用户拒绝，保持当前模式"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class PlanEnterToolExecutor implements ToolExecutor<PlanEnterDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.PLAN_ENTER;
	}

	/**
	 * 执行进入 plan 模式决策（回调委托）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link PlanEnterDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * </p>
	 * @param decision 领域决策（EnterPlan 信号）
	 * @param ctx 执行上下文（携带 callbacks）
	 * @return 执行结果（text 给 LLM，无 structured）
	 */
	@Override
	public ToolExecutionResult execute(PlanEnterDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case PlanEnterDecision.EnterPlan d -> enterPlan(ctx);
		};
	}

	/**
	 * 回调 application 层执行：切换 PermissionMode 到 PLAN。
	 * <p>
	 * application 层 {@code onEnterPlan} 实现内部已 catch
	 * 所有异常（InterruptedException/TimeoutException/其他）并 返回 {@code DENY}，本方法无需再 catch。ALLOW
	 * 表示用户同意且已切换 PermissionMode；DENY 表示用户拒绝或异常。
	 * </p>
	 * @param ctx 执行上下文
	 * @return 执行结果（text 为结果文本，无 structured）
	 */
	private ToolExecutionResult enterPlan(ToolExecutionContext ctx) {
		String toolCallId = ctx.request().toolUseId();
		try {
			PermissionEffect decision = ctx.callbacks().onEnterPlan(toolCallId);
			if (decision != PermissionEffect.ALLOW) {
				log.info("[PLAN-ENTER] 用户拒绝进入 plan 模式");
				return ToolExecutionResult.successText("用户拒绝了进入 plan 模式的请求。请在当前模式继续工作。");
			}
			log.info("[PLAN-ENTER] 已进入 plan 模式");
			return ToolExecutionResult
				.successText("已进入 plan 模式（只读）。请按 5 阶段工作流（理解->设计->评审->终稿->退出）进行任务规划，" + "完成后调用 ExitPlanMode 退出。");
		}
		catch (Exception e) {
			// 兜底：callbacks 实现异常未捕获时（理论不应发生），避免让 LLM 收到无响应
			log.error("[PLAN-ENTER] 进入 plan 模式回调异常", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "进入 plan 模式失败: " + e.getMessage());
		}
	}

}
