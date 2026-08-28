package com.yuemo.ai.chat.infrastructure.ai.tool.executor.exitplanmode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode.ExitPlanModeDecision;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;

import lombok.extern.slf4j.Slf4j;

/**
 * ExitPlanMode 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link ExitPlanModeDecision.ExitPlan}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.exitplanmode.ExitPlanModeToolPolicy}
 * 决策产生），执行：通过 {@code ctx.callbacks().onExitPlan(toolCallId)} 回调 application 层（询问用户 + 恢复
 * PermissionMode） -> 将 plan 内容写入 {@code .yuemoagent/plans/{slug}.md} -> 返回提示文本。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做回调委托、plan 文件写入与结果格式化，不接触任何领域 ID（sessionId/turnId/stepId）。 对齐
 * "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则--所有领域 ID 由 application 层 {@code OrchestratorStreamCallbacks}
 * 从 session 聚合根自查。
 * </p>
 *
 * <p>
 * <b>路径解析必须用 WorkspaceLayout</b>：遵循 CLAUDE.md 第 7 条规则，外部代码不得自行拼接路径字符串，
 * 通过 {@link WorkspaceLayout#projectPlansDir(Path)} 获取 plans 目录。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TB
 *     A["execute(ExitPlan, ctx)"] --> B["ctx.callbacks().onExitPlan(toolCallId)"]
 *     B -->|ALLOW| C{"planFile 字段非空?"}
 *     B -->|DENY| H["返回 用户拒绝，继续 plan 模式"]
 *     C -- 是 --> D["提取文件名，组合到 projectPlansDir 下"]
 *     C -- 否 --> E["自动生成文件名（时间戳-plan.md）"]
 *     D --> F["Files.writeString 写入 plan 内容"]
 *     E --> F
 *     F --> G["返回 已退出 plan 模式 + plan 路径"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class ExitPlanModeToolExecutor implements ToolExecutor<ExitPlanModeDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.EXIT_PLAN_MODE;
	}

	/**
	 * 执行退出 plan 模式决策（回调委托 + plan 文件写入）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link ExitPlanModeDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * </p>
	 * @param decision 领域决策（携带 plan 内容与 planFile）
	 * @param ctx 执行上下文（携带 callbacks）
	 * @return 执行结果（text 给 LLM，无 structured）
	 */
	@Override
	public ToolExecutionResult execute(ExitPlanModeDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case ExitPlanModeDecision.ExitPlan d -> exitPlan(d, ctx);
		};
	}

	/**
	 * 回调 application 层执行权限询问 + PermissionMode 恢复，然后写入 plan 文件。
	 * <p>
	 * application 层 {@code onExitPlan} 实现内部已 catch 所有异常并返回 {@code DENY}，本方法无需再 catch。
	 * ALLOW 表示用户同意且已恢复 PermissionMode；DENY 表示用户拒绝或异常。
	 * </p>
	 * @param d 退出 plan 决策（携带 plan 内容与 planFile）
	 * @param ctx 执行上下文
	 * @return 执行结果（text 为结果文本，无 structured）
	 */
	private ToolExecutionResult exitPlan(ExitPlanModeDecision.ExitPlan d, ToolExecutionContext ctx) {
		String toolCallId = ctx.request().toolUseId();
		Workspace workspace = ctx.request().workspace();

		try {
			PermissionEffect decision = ctx.callbacks().onExitPlan(toolCallId);
			if (decision != PermissionEffect.ALLOW) {
				log.info("[EXIT-PLAN-MODE] 用户拒绝退出 plan 模式");
				return ToolExecutionResult.successText("用户拒绝了退出 plan 模式的请求。请继续在 plan 模式完善计划。");
			}

			// 用户同意：PermissionMode 已由 application 层恢复。本层写入 plan 文件（IO 操作）
			String planPath = writePlanFile(d.plan(), d.planFile(), workspace);

			log.info("[EXIT-PLAN-MODE] 已退出 plan 模式，plan 文件={}", planPath);
			return ToolExecutionResult.successText("已退出 plan 模式。计划文件路径: " + planPath + "。coder 将自动读取该 plan 文件并按计划执行。");
		}
		catch (Exception e) {
			log.error("[EXIT-PLAN-MODE] 退出 plan 模式回调异常", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "退出 plan 模式失败: " + e.getMessage());
		}
	}

	/**
	 * 将 plan 内容写入 plans 目录下的 .md 文件（相对于 cwd，使用 / 分隔符）。
	 * <p>
	 * 文件名策略：优先使用 LLM 传入的 planFile（提取文件名部分防路径遍历）； 为空时自动生成（时间戳-plan.md）。 写入前确保 plans 目录存在。
	 * </p>
	 * @param plan 计划内容（完整的 markdown 文本）
	 * @param planFile LLM 显式传入的计划文件名（可为 null/空）
	 * @param workspace 工作区聚合根（提供 cwd）
	 * @return plan 文件的相对路径（相对于 cwd，使用 / 分隔符）
	 * @throws IOException 文件写入失败时抛出
	 */
	private String writePlanFile(String plan, String planFile, Workspace workspace) throws IOException {
		Path cwd = workspace.cwd();
		// 路径解析必须用 WorkspaceLayout 专用方法，禁止外部自行拼接
		Path plansDir = WorkspaceLayout.projectPlansDir(cwd);
		Files.createDirectories(plansDir);

		// 文件名解析：优先 LLM 传入，回退自动生成
		String fileName = resolveFileName(planFile);

		Path planFilePath = plansDir.resolve(fileName);
		Files.writeString(planFilePath, plan);
		return toRelativePath(planFilePath, cwd);
	}

	/**
	 * 解析 plan 文件名（防路径遍历）。
	 * <p>
	 * 若 LLM 传入 planFile，提取文件名部分（{@code getFileName()}）防路径遍历（如 {@code ../../etc/passwd}）；
	 * 为空或无法提取时自动生成（时间戳-plan.md）。
	 * </p>
	 * @param planFile LLM 显式传入的计划文件名（可为 null/空）
	 * @return 安全的文件名字符串
	 */
	private String resolveFileName(String planFile) {
		if (planFile != null && !planFile.isBlank()) {
			// 提取文件名部分，组合到 plansDir 下，防路径遍历（如 ../../etc/passwd）
			// getFileName() 对 "foo/" 或 "." 返回 null，需判 null 避免 NPE
			Path fileNamePath = Path.of(planFile).getFileName();
			if (fileNamePath != null) {
				return fileNamePath.toString();
			}
			log.warn("[EXIT-PLAN-MODE] planFile 无法提取文件名（可能为目录或根路径）: planFile={}", planFile);
		}
		// 自动生成文件名：时间戳-plan.md
		return System.currentTimeMillis() + "-plan.md";
	}

	/** 将绝对路径转为相对于 cwd 的路径，使用 / 分隔符（跨平台一致）。 */
	private String toRelativePath(Path absolute, Path cwd) {
		return cwd.relativize(absolute).toString().replace('\\', '/');
	}

}
