package com.yuemo.ai.chat.domain.model.configuration;

/**
 * 权限评估结果（sealed interface）。
 *
 * <p>
 * {@link com.yuemo.ai.chat.domain.service.PermissionEvaluator} 评估规则后的返回值。 用 Java 21
 * sealed interface 表达 Allow/Deny/Ask 三态，每个结果携带评估原因，便于日志、调试和前端展示。
 * </p>
 *
 * <p>
 * 与 {@link com.yuemo.ai.chat.domain.enums.PermissionEffect} 的区别：
 * </p>
 * <ul>
 * <li>{@code PermissionEffect} 是规则的静态效果枚举（ALLOW/DENY/ASK），用于规则定义</li>
 * <li>{@code PermissionDecision} 是评估后的动态结果，携带 reason/errorCode 等上下文信息</li>
 * </ul>
 *
 * <p>
 * 三种结果语义：
 * </p>
 * <ul>
 * <li>{@link Allow} - 直接放行，无需询问用户</li>
 * <li>{@link Deny} - 直接拒绝，无需询问用户。携带 errorCode 供前端展示和日志分类</li>
 * <li>{@link Ask} - 需要弹窗询问用户。调用方收到后组装 PermissionAskPort.ask 参数发起阻塞询问</li>
 * </ul>
 *
 * <p>
 * 评估流程（对齐 claude code 的 hasPermissionsToUseToolInner 决策顺序）：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["PermissionEvaluator.evaluate"] --> B{整工具 deny?}
 *     B -->|是| D1["Deny"]
 *     B -->|否| C{整工具 ask?}
 *     C -->|是| A1["Ask"]
 *     C -->|否| D{mode 放行?}
 *     D -->|bypassPermissions| A2["Allow"]
 *     D -->|plan + 修改类工具| D2["Deny"]
 *     D -->|acceptEdits + 编辑类工具| A3["Allow"]
 *     D -->|default| E{allow 规则命中?}
 *     E -->|是| A4["Allow"]
 *     E -->|否| A5["Ask"]
 * ```
 * @formatter:on
 */
public sealed interface PermissionDecision
		permits PermissionDecision.Allow, PermissionDecision.Deny, PermissionDecision.Ask {

	/**
	 * 评估原因（便于日志、调试和前端展示）。
	 * @return 原因描述
	 */
	String reason();

	/**
	 * 直接允许执行。
	 *
	 * @param reason 允许原因（如 "bypass_permissions 模式"、"allow 规则命中"）
	 */
	record Allow(String reason) implements PermissionDecision {
	}

	/**
	 * 直接拒绝执行。
	 *
	 * @param reason 拒绝原因（如 "deny 规则命中"、"plan 模式禁止修改类工具"）
	 * @param errorCode 错误码，用于前端展示和日志分类（如 "permission_denied"、"plan_mode_restricted"）
	 */
	record Deny(String reason, String errorCode) implements PermissionDecision {
	}

	/**
	 * 需要弹窗询问用户。
	 *
	 * @param reason 询问原因（如 "ask 规则命中"、"默认行为：未匹配任何 allow/deny 规则"）
	 */
	record Ask(String reason) implements PermissionDecision {
	}

}
