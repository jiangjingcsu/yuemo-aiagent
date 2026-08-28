package com.yuemo.ai.chat.domain.service;

import java.util.Optional;

import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.model.configuration.PermissionDecision;

/**
 * 权限守卫（领域服务）。
 *
 * <p>
 * 基于 {@link PermissionMode} 状态机和 {@link ToolCategory} 工具分类做权限决策，返回
 * {@link PermissionDecision}。本类是工具执行管线的外层守卫，由 ParallelToolCallingManager 在
 * {@code callback.call} 之前调用。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：仅做 PermissionMode × ToolCategory 的状态机决策，不调用
 * {@link PermissionEvaluator}（规则匹配）、不调用 {@code PermissionAskPort}（用户询问）。 调用方收到
 * {@link PermissionDecision.Ask} 后自行调用 {@code PermissionAskPort} 发起阻塞询问。本类无 IO 依赖、无状态，
 * 与 {@link PermissionEvaluator} 同层级。
 * </p>
 *
 * <p>
 * <b>决策矩阵</b>（PermissionMode × ToolCategory）：
 * </p>
 * <table border="1">
 * <caption>PermissionMode × ToolCategory 决策矩阵</caption>
 * <tr>
 * <th>PermissionMode \ ToolCategory</th>
 * <th>READ_ONLY</th>
 * <th>MUTATE_FILE</th>
 * <th>EXECUTE</th>
 * <th>NETWORK</th>
 * <th>未识别(empty)</th>
 * </tr>
 * <tr>
 * <td>DEFAULT</td>
 * <td>Allow</td>
 * <td>Ask</td>
 * <td>Ask</td>
 * <td>Ask</td>
 * <td>Ask</td>
 * </tr>
 * <tr>
 * <td>ACCEPT_EDITS</td>
 * <td>Allow</td>
 * <td>Allow</td>
 * <td>Ask</td>
 * <td>Ask</td>
 * <td>Ask</td>
 * </tr>
 * <tr>
 * <td>PLAN</td>
 * <td>Allow</td>
 * <td>Deny</td>
 * <td>Deny</td>
 * <td>Deny</td>
 * <td>Deny</td>
 * </tr>
 * <tr>
 * <td>BYPASS_PERMISSIONS</td>
 * <td>Allow</td>
 * <td>Allow</td>
 * <td>Allow</td>
 * <td>Allow</td>
 * <td>Allow</td>
 * </tr>
 * </table>
 *
 * <p>
 * <b>设计依据</b>：
 * </p>
 * <ul>
 * <li>DEFAULT 模式下 READ_ONLY 默认 Allow，对齐 claude code 默认行为（Read/Glob/Grep 默认 allow）； 其他工具默认
 * Ask，等待集成 {@link PermissionEvaluator} 后才能按规则评估（Phase 5+）。</li>
 * <li>ACCEPT_EDITS 模式仅自动 Allow 文件编辑类工具（Edit/Write），对齐 claude code；Bash 等副作用工具仍按规则评估。</li>
 * <li>PLAN 模式禁所有修改类工具（含未识别工具，按保守策略 Deny）。</li>
 * <li>BYPASS_PERMISSIONS 模式所有工具自动 Allow（bypass-immune 敏感路径检查留到 Phase 5）。</li>
 * </ul>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["check(mode, category, toolName)"] --> B{mode?}
 *     B -->|BYPASS_PERMISSIONS| Z1["Allow"]
 *     B -->|PLAN| C1{category isReadOnly?}
 *     C1 -->|是| Z1
 *     C1 -->|否| Z2["Deny PLAN_MODE_RESTRICTED"]
 *     B -->|ACCEPT_EDITS| C2{category == MUTATE_FILE?}
 *     C2 -->|是| Z1
 *     C2 -->|否| Z3["Ask"]
 *     B -->|DEFAULT| C3{category isReadOnly?}
 *     C3 -->|是| Z1
 *     C3 -->|否| Z3
 * ```
 * @formatter:on
 */
public class PermissionGuard {

	/** PLAN 模式禁用修改类工具的错误码（前端展示 + 日志分类用） */
	private static final String ERROR_CODE_PLAN_MODE_RESTRICTED = "PLAN_MODE_RESTRICTED";

	/**
	 * 评估权限决策。
	 * <p>
	 * 基于 PermissionMode × ToolCategory 决策矩阵返回 Allow/Deny/Ask。调用方收到 Ask 后自行调用
	 * PermissionAskPort 发起阻塞询问。
	 * </p>
	 * @param mode 会话级权限模式，不能为 null
	 * @param category 工具危险类别，empty 表示未注册工具（如 MCP 工具未实现 toolCategory）
	 * @param toolName 工具名（用于 reason 上下文），不能为 null 或空
	 * @return 权限决策
	 */
	public PermissionDecision check(PermissionMode mode, Optional<ToolCategory> category, String toolName) {
		if (mode == null) {
			throw new IllegalArgumentException("mode 不能为空");
		}
		if (toolName == null || toolName.isBlank()) {
			throw new IllegalArgumentException("toolName 不能为空");
		}

		return switch (mode) {
			case BYPASS_PERMISSIONS -> allow(mode, toolName, category);
			case PLAN ->
				category.map(c -> c.isReadOnly() ? allow(mode, toolName, category) : denyByPlan(mode, toolName, c))
					.orElseGet(() -> denyByPlan(mode, toolName, null));
			case ACCEPT_EDITS ->
				category.map(c -> c.isReadOnly() || c == ToolCategory.MUTATE_FILE ? allow(mode, toolName, category)
						: ask(mode, toolName, c))
					.orElseGet(() -> ask(mode, toolName, null));
			case DEFAULT -> category.map(c -> c.isReadOnly() ? allow(mode, toolName, category) : ask(mode, toolName, c))
				.orElseGet(() -> ask(mode, toolName, null));
		};
	}

	private static PermissionDecision allow(PermissionMode mode, String toolName, Optional<ToolCategory> category) {
		String reason = String.format("PermissionMode=%s, category=%s, tool=%s → Allow", mode.code(),
				category.map(ToolCategory::code).orElse("unknown"), toolName);
		return new PermissionDecision.Allow(reason);
	}

	private static PermissionDecision ask(PermissionMode mode, String toolName, ToolCategory category) {
		String reason = String.format("PermissionMode=%s, category=%s, tool=%s → Ask（默认行为，等待集成规则评估）", mode.code(),
				category == null ? "unknown" : category.code(), toolName);
		return new PermissionDecision.Ask(reason);
	}

	private static PermissionDecision denyByPlan(PermissionMode mode, String toolName, ToolCategory category) {
		String reason = String.format("PermissionMode=PLAN, category=%s, tool=%s → Deny（PLAN 模式禁用修改类工具）",
				category == null ? "unknown" : category.code(), toolName);
		return new PermissionDecision.Deny(reason, ERROR_CODE_PLAN_MODE_RESTRICTED);
	}

}
