package com.yuemo.ai.chat.domain.port.gateway;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;

/**
 * 工具执行门禁结果 -- 由 application 层 {@link StreamCallbacks#onToolGate} 返回。
 * <p>
 * 替代原 infrastructure 层 {@code ParallelToolCallingManager} 内联的权限决策+白名单检查+路径安全预检查+
 * 权限询问编排。门禁逻辑全部收敛到 application 层，infra 层只管"门禁通过则执行，拒绝则返回错误"。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["onToolGate(toolCallId, toolName, inputJson, permissionInput, toolPath, toolCategory)"] --> B["PermissionService.decide"]
 *     B --> C{"finalDecision?"}
 *     C -->|Allow| D["Proceed"]
 *     C -->|Deny| E["Deny(reason, errorCode)"]
 *     C -->|Ask| F{"TurnToolWhitelistHolder.contains?"}
 *     F -->|命中| D
 *     F -->|未命中| G["onPermissionAsk 阻塞询问"]
 *     G -->|用户允许| H["路径安全预检查"]
 *     G -->|用户拒绝| E
 *     H -->|路径在 Workspace 内| D
 *     H -->|路径越权 + guardDecision Allow| D
 *     H -->|路径越权 + guardDecision Deny| E
 *     H -->|路径越权 + guardDecision Ask| G
 * ```
 * @formatter:on
 */
public sealed interface ToolGateResult {

	/**
	 * 门禁通过，允许工具执行。
	 */
	record Proceed() implements ToolGateResult {
	}

	/**
	 * 门禁拒绝，工具不可执行。
	 *
	 * @param reason 拒绝原因（人类可读）
	 * @param errorCode 错误码（对应 {@link ToolResultCode}）
	 */
	record Deny(String reason, String errorCode) implements ToolGateResult {
	}

	/** 快捷工厂方法 */
	static Proceed proceed() {
		return new Proceed();
	}

	static Deny deny(String reason, String errorCode) {
		return new Deny(reason, errorCode);
	}

}
