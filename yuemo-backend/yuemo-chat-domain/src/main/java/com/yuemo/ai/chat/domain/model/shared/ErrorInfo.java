package com.yuemo.ai.chat.domain.model.shared;

import java.util.Map;

import com.yuemo.ai.chat.domain.enums.ErrorDescriptor;

/**
 * 错误信息值对象。
 * <p>
 * 统一封装错误信息，包含用户可读消息、错误码字符串、可选的详细上下文、以及是否可重试标记。
 * </p>
 * <p>
 * 所有失败事件（{@code TurnFailed}/{@code StepFailed}/{@code ToolFailed}/
 * {@code CompactionFailed}）通过本对象携带错误码，前端按 {@link #code} 字符串做差异化提示。
 * </p>
 *
 * <p>
 * <b>构造方式</b>：推荐通过 {@link #from(ErrorDescriptor, Object...)} 工厂方法从
 * {@link ErrorDescriptor} 派生，避免在调用方硬编码 code/message 字符串。保留紧凑构造方法供测试/特殊场景使用。
 * </p>
 *
 * <p>
 * <b>message 的消费者</b>：专服务于 LLM（回流到 LLM 上下文）。前端根据 code 渲染文案，不依赖 message。 后端 message
 * 模板包含完整描述（标签 + 细节），前端文案库独立维护静态标签。两者各自优化方向不同。
 * </p>
 *
 * @param message 用户可读的错误消息
 * @param code 错误码字符串（带命名空间前缀，如
 * {@code "app_session_not_found"}、{@code "tool_execution_failed"}， 前端按 code 匹配文案/图标）
 * @param details 详细上下文，可 null
 * @param retryable 是否可自动重试。true 表示瞬时错误（网络抖动、5xx、超时等），值得重试； false
 * 表示永久错误（鉴权失败、余额不足、请求格式错误等），不应重试。可传 null 表示未知
 */
public record ErrorInfo(String message, String code, Map<String, Object> details, Boolean retryable) {

	/**
	 * 紧凑构造方法：retryable 默认为 null（未知）。
	 * <p>
	 * 适用于不关心重试性的场景（如工具执行失败、压缩失败等业务错误），调用方无需显式传 retryable。
	 * </p>
	 */
	public ErrorInfo(String message, String code, Map<String, Object> details) {
		this(message, code, details, null);
	}

	/**
	 * 从 {@link ErrorDescriptor} 派生 ErrorInfo（不带 details）。
	 * <p>
	 * message 由 {@link ErrorDescriptor#format(Object...)} 拼接，retryable 由
	 * {@link ErrorDescriptor#retryable()} 提供。
	 * </p>
	 * @param ec 错误码枚举（非 null，支持 {@link com.yuemo.ai.chat.domain.enums.TransportError} /
	 * {@link com.yuemo.ai.chat.domain.enums.AppError} /
	 * {@link com.yuemo.ai.chat.domain.enums.ToolResultCode}）
	 * @param args 消息模板动态参数
	 * @return ErrorInfo 实例
	 */
	public static ErrorInfo from(ErrorDescriptor ec, Object... args) {
		return new ErrorInfo(ec.format(args), ec.code(), null, ec.retryable());
	}

	/**
	 * 从 {@link ErrorDescriptor} 派生 ErrorInfo（带 details）。
	 * @param ec 错误码枚举（非 null）
	 * @param details 详细上下文（可 null）
	 * @param args 消息模板动态参数
	 * @return ErrorInfo 实例
	 */
	public static ErrorInfo from(ErrorDescriptor ec, Map<String, Object> details, Object... args) {
		return new ErrorInfo(ec.format(args), ec.code(), details, ec.retryable());
	}

}
