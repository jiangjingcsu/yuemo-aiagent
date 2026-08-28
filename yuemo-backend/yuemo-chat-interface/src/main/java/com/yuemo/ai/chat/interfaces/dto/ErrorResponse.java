package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.ErrorDescriptor;

/**
 * 错误响应 DTO。
 * <p>
 * 统一的 API 错误响应格式，包含错误码、错误消息、可选的字段级错误详情，以及是否可重试标记。
 * </p>
 *
 * <p>
 * <b>构造方式</b>：推荐通过 {@link #from(ErrorDescriptor, Object...)} 工厂方法从
 * {@link ErrorDescriptor} 派生，避免在调用方硬编码 code/message 字符串。
 * </p>
 *
 * @param code 错误码
 * @param message 错误消息
 * @param details 字段级错误详情，仅在校验失败等需要结构化错误的场景填充，其他场景为 null
 * @param retryable 是否可自动重试。true 表示瞬时错误值得重试，false 表示永久错误不应重试， 可为 null 表示未知
 */
public record ErrorResponse(String code, String message, List<String> details, Boolean retryable) {

	/**
	 * 从 {@link ErrorDescriptor} 派生 ErrorResponse（不带 details）。
	 * <p>
	 * message 由 {@link ErrorDescriptor#format(Object...)} 拼接，retryable 由
	 * {@link ErrorDescriptor#retryable()} 提供。
	 * </p>
	 * @param ec 错误码枚举（非 null）
	 * @param args 消息模板动态参数
	 * @return ErrorResponse 实例
	 */
	public static ErrorResponse from(ErrorDescriptor ec, Object... args) {
		return new ErrorResponse(ec.code(), ec.format(args), null, ec.retryable());
	}

	/**
	 * 从 {@link ErrorDescriptor} 派生 ErrorResponse（带 details）。
	 * @param ec 错误码枚举（非 null）
	 * @param details 字段级错误详情
	 * @param args 消息模板动态参数
	 * @return ErrorResponse 实例
	 */
	public static ErrorResponse from(ErrorDescriptor ec, List<String> details, Object... args) {
		return new ErrorResponse(ec.code(), ec.format(args), details, ec.retryable());
	}

}
