package com.yuemo.ai.chat.interfaces.advice;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.ErrorDescriptor;
import com.yuemo.ai.chat.domain.enums.TransportError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.interfaces.dto.ErrorResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebInputException;

/**
 * 全局异常处理。
 * <p>
 * 统一处理各类异常，返回标准错误响应。HTTP 状态码与错误码 message 全部从 {@link ErrorDescriptor} 派生，
 * 业务异常统一通过 {@link BusinessException} 携带 {@link ErrorDescriptor}（实际为 {@link AppError} 或
 * {@link TransportError}），由本类翻译为 HTTP 响应。
 * </p>
 *
 * <p>
 * <b>HTTP 状态码取值规则</b>：BusinessException 的 errorCode 类型为 {@link ErrorDescriptor} 顶层接口，
 * 但只有 {@link AppError} 和 {@link TransportError} 有 {@code httpStatus()} 方法。本 handler 通过
 * {@code instanceof} 判断后取 httpStatus；非二者（如 {@link com.yuemo.ai.chat.domain.enums.ToolResultCode}
 * 误用，理论不应发生）兜底 500。
 * </p>
 *
 * <p>
 * 异常处理流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A[抛出异常] --> B["GlobalExceptionHandler\n@ExceptionHandler"]
 *     B --> C[BusinessException]
 *     B --> E[MethodArgumentNotValidException]
 *     B --> K["ServerWebInputException\nHttpMessageNotReadableException"]
 *     B --> F["IllegalArgumentException\n聚合根/值对象不变量校验"]
 *     B --> G[其他异常 Exception]
 *     C --> H["instanceof AppError/TransportError\n取 httpStatus + ErrorResponse.from(ec, args)"]
 *     E --> I["HTTP 400 VALIDATION_ERROR\n携带 details 字段级错误"]
 *     K --> L["HTTP 400 PARAM_MISSING\n或 JSON_PARSE_ERROR"]
 *     F --> M["HTTP 400 BAD_REQUEST\n携带原异常 message"]
 *     G --> J[HTTP 500 INTERNAL_ERROR]
 * ```
 * @formatter:on
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

	/**
	 * 业务异常：从 {@link ErrorDescriptor} 读取 HTTP 状态码与消息。
	 * <p>
	 * 所有 application/domain 层抛出的、面向前端的业务异常都通过 {@link BusinessException} 携带
	 * {@link ErrorDescriptor}（实际为 {@link AppError} 或 {@link TransportError}），由本方法统一翻译。
	 * 状态码通过 instanceof 取 {@link AppError#httpStatus()} 或
	 * {@link TransportError#httpStatus()}； 不在 handler 中按异常类型硬编码。
	 * </p>
	 */
	@ExceptionHandler(BusinessException.class)
	public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
		ErrorDescriptor ec = e.errorCode();
		int httpStatus = resolveHttpStatus(ec);
		// ponytail: 末位传入 e 触发 SLF4J 打印堆栈，定位业务代码抛出位置
		log.warn("业务异常: code={} | message={}", ec.code(), e.getMessage(), e);
		return ResponseEntity.status(httpStatus).body(ErrorResponse.from(ec, e.args()));
	}

	/**
	 * 聚合根/值对象不变量校验失败。
	 * <p>
	 * domain 层的 {@code IllegalArgumentException}（如 {@code WorkspaceId.of}、
	 * {@code Session.archive} 参数校验、 {@code Workspace.addExtraDir} 等）属于请求参数语义错误，统一翻译为 HTTP
	 * 400 + {@link AppError#BAD_REQUEST}， 携带原异常 message 作为详情，避免落到兜底 handler 误报 500。
	 * </p>
	 * <p>
	 * ponytail: 简化方案——所有 IllegalArgumentException 都用 BAD_REQUEST 错误码， 不区分具体校验场景。
	 * 天花板：若未来需为不同校验场景提供差异化错误码（如 UUID 格式错误 vs 工作目录越权）， 可让 domain 层 抛
	 * {@link BusinessException} 携带对应 {@link AppError} 替代 IllegalArgumentException。
	 * </p>
	 */
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException e) {
		String reason = e.getMessage() != null ? e.getMessage() : "";
		log.warn("参数校验失败: code={} | message={}", AppError.BAD_REQUEST.code(), reason, e);
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ErrorResponse.from(AppError.BAD_REQUEST, reason));
	}

	/** 参数校验失败：提取字段级错误填入 details，便于前端精确定位 */
	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e) {
		var fieldErrors = e.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
			.toList();
		log.warn("参数校验失败: {}", fieldErrors, e);
		return ResponseEntity.status(HttpStatus.BAD_REQUEST)
			.body(ErrorResponse.from(AppError.VALIDATION_ERROR, fieldErrors));
	}

	/**
	 * 必填参数缺失 / 请求体 JSON 解析失败。
	 * <p>
	 * 两种异常都是 400 BAD_REQUEST，错误码分别为 {@link AppError#PARAM_MISSING} 和
	 * {@link AppError#JSON_PARSE_ERROR}，合并为一个 handler 减少样板代码。
	 * </p>
	 */
	@ExceptionHandler({ ServerWebInputException.class, HttpMessageNotReadableException.class })
	public ResponseEntity<ErrorResponse> handleBadRequest(Exception e) {
		AppError ec = (e instanceof ServerWebInputException) ? AppError.PARAM_MISSING : AppError.JSON_PARSE_ERROR;
		String reason = e.getMessage() != null ? e.getMessage() : "";
		log.warn("请求参数错误: code={} | message={}", ec.code(), reason, e);
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ErrorResponse.from(ec, reason));
	}

	/** 兜底异常：未识别的异常统一返回 500，避免泄露内部堆栈给前端 */
	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> handleException(Exception e) {
		log.error("未知异常: {}", e.getMessage(), e);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
			.body(ErrorResponse.from(AppError.INTERNAL_ERROR));
	}

	/**
	 * 从 {@link ErrorDescriptor} 解析 HTTP 状态码。
	 * <p>
	 * 通过 instanceof 判断 errorCode 实际类型，取 {@link AppError#httpStatus()} 或
	 * {@link TransportError#httpStatus()}。
	 * {@link com.yuemo.ai.chat.domain.enums.ToolResultCode} 无 httpStatus，理论不应通过
	 * BusinessException 抛出，兜底返回 500。
	 * </p>
	 */
	private int resolveHttpStatus(ErrorDescriptor ec) {
		if (ec instanceof AppError ae) {
			return ae.httpStatus();
		}
		if (ec instanceof TransportError te) {
			return te.httpStatus();
		}
		// ponytail: 兜底——ToolResultCode 不应通过 BusinessException 抛出，若发生则记日志后用 500
		log.warn("BusinessException 携带了无 httpStatus 的 ErrorDescriptor: {}, 兜底 500", ec.getClass().getName());
		return HttpStatus.INTERNAL_SERVER_ERROR.value();
	}

}
