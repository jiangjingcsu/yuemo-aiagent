package com.yuemo.ai.chat.infrastructure.ai.tool.executor;

import java.io.Serial;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;

/**
 * 工具执行异常 —— 由 {@link ToolExecutor} 实现类抛出，携带 {@link ToolResultCode} 供
 * {@link com.yuemo.ai.chat.infrastructure.ai.tool.adapter.DomainToolCallbackAdapter}
 * 统一转换为 {@link com.yuemo.ai.chat.domain.model.session.event.ToolEnded} 事件（code≠SUCCESS） 的
 * {@link com.yuemo.ai.chat.domain.model.shared.ErrorInfo}。
 *
 * <p>
 * <b>设计动机</b>：统一异常路径。ToolExecutor 内部的业务级失败（如目录不存在、参数错误）与系统级异常 （如
 * IOException、SecurityException）一律抛出本异常，由 DomainToolCallbackAdapter 的 catch 块统一处理， 避免异常被
 * catch 包装为 {@code ToolExecutionResult.failure(...)} 走 ToolEnded 成功事件流（语义混乱）。
 * </p>
 *
 * <p>
 * <b>message 原文原则</b>：构造时直接传原始诊断信息（如 {@code "搜索目录不存在: /foo"}）， <b>不</b>通过
 * {@link ToolResultCode#format} 拼接 {@code "工具执行失败: "} 前缀。理由：
 * </p>
 * <ul>
 * <li>{@link ToolResultCode} 已通过 code 字段标识错误性质，前端按 code 做差异化提示</li>
 * <li>{@code ToolEnded} 事件 code≠SUCCESS 已标识失败，无需在 message 中重复声明「错误」</li>
 * <li>LLM 拿到纯净诊断信息能更精准决策（如「搜索目录不存在」→ 改用其他路径）</li>
 * </ul>
 *
 * <p>
 * <b>ToolResultCode 选择</b>：
 * </p>
 * <ul>
 * <li>权限相关（SecurityException、PermissionGuard Deny）→
 * {@link ToolResultCode#PERMISSION_DENIED}</li>
 * <li>其他工具执行失败（IO 错误、参数错误、目录不存在等）→ {@link ToolResultCode#EXECUTION_FAILED}</li>
 * </ul>
 *
 * @param errorCode 错误码（决定 ErrorInfo.code 与 retryable）
 * @param message 原始诊断信息（直接作为 ErrorInfo.message 与 LLM 返回文本）
 * @param cause 可选根因异常
 */
public class ToolExecutionException extends RuntimeException {

	@Serial
	private static final long serialVersionUID = 1L;

	private final ToolResultCode errorCode;

	/**
	 * 构造工具执行异常（无根因）。
	 * @param errorCode 错误码（非 null）
	 * @param message 原始诊断信息（不通过 ToolResultCode.format 拼接前缀）
	 */
	public ToolExecutionException(ToolResultCode errorCode, String message) {
		super(message);
		this.errorCode = errorCode;
	}

	/**
	 * 构造工具执行异常（携带根因）。
	 * @param errorCode 错误码（非 null）
	 * @param message 原始诊断信息
	 * @param cause 根因异常（如 IOException、SecurityException）
	 */
	public ToolExecutionException(ToolResultCode errorCode, String message, Throwable cause) {
		super(message, cause);
		this.errorCode = errorCode;
	}

	public ToolResultCode errorCode() {
		return errorCode;
	}

}
