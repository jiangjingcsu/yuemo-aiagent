package com.yuemo.ai.chat.domain.exception;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ErrorDescriptor;
import com.yuemo.ai.chat.domain.enums.TransportError;

/**
 * 业务异常 —— 面向前端的业务错误统一载体。
 *
 * <p>
 * 所有由 application/domain 层抛出的、需要返回给前端的业务异常都用本类表达，
 * 携带 {@link ErrorDescriptor} 错误码和动态参数。 {@code GlobalExceptionHandler} 通过
 * {@code @ExceptionHandler(BusinessException.class)} 统一拦截， 从 {@link ErrorDescriptor} 读取
 * code/retryable，从 {@link AppError} 或 {@link TransportError} 的 {@code httpStatus()} 读取 HTTP
 * 状态码，从 {@link ErrorDescriptor#format(Object...)} 拼接消息。
 * </p>
 *
 * <p>
 * <b>设计原则</b>：不按 HTTP 状态码（NotFound/Conflict/BadRequest）派生子类， 由
 * {@link AppError#httpStatus()} 表达状态码差异，减少异常类数量。如需在 catch 中区分场景，用
 * {@code e.errorCode()} 判断。
 * </p>
 *
 * <p>
 * <b>errorCode 类型</b>：接受 {@link ErrorDescriptor} 顶层接口，运行时实际只承载
 * {@link AppError} 或 {@link TransportError}（二者有 {@code httpStatus()}）。
 * {@link com.yuemo.ai.chat.domain.enums.ToolResultCode} 不应通过本异常抛出——工具执行失败应使用
 * {@code ToolExecutionException} 携带 {@link com.yuemo.ai.chat.domain.enums.ToolResultCode}。
 * </p>
 *
 * <p>
 * 异常处理流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant App as Application/Domain
 *     participant BE as BusinessException
 *     participant Handler as GlobalExceptionHandler
 *     participant EC as ErrorDescriptor
 *     participant Resp as ErrorResponse
 *
 *     App->>BE: throw new BusinessException(AppError.SESSION_BUSY, sessionId)
 *     BE->>Handler: @ExceptionHandler 拦截
 *     Handler->>EC: errorCode.code() / format(args)
 *     Handler->>EC: instanceof AppError/TransportError → httpStatus()
 *     Handler->>Resp: ErrorResponse.from(ec, args)
 *     Resp-->>App: HTTP 409 + {code, message, retryable}
 * ```
 * @formatter:on
 */
public class BusinessException extends RuntimeException {

	private final ErrorDescriptor errorCode;

	/** 消息模板的动态参数（transient 避免序列化），可能为 null 或空数组 */
	private final transient Object[] args;

	/**
	 * 构造业务异常。
	 * @param errorCode 错误码枚举（非 null，预期为 {@link AppError} 或 {@link TransportError}）
	 * @param args 消息模板的动态参数，用于 {@link ErrorDescriptor#format(Object...)}
	 */
	public BusinessException(ErrorDescriptor errorCode, Object... args) {
		super(errorCode.format(args));
		this.errorCode = errorCode;
		this.args = args;
	}

	/**
	 * 构造业务异常并携带原因异常。
	 * @param errorCode 错误码枚举（非 null，预期为 {@link AppError} 或 {@link TransportError}）
	 * @param cause 原始异常（用于日志留痕，不泄露给前端）
	 * @param args 消息模板的动态参数
	 */
	public BusinessException(ErrorDescriptor errorCode, Throwable cause, Object... args) {
		super(errorCode.format(args), cause);
		this.errorCode = errorCode;
		this.args = args;
	}

	public ErrorDescriptor errorCode() {
		return errorCode;
	}

	public Object[] args() {
		return args;
	}

}
