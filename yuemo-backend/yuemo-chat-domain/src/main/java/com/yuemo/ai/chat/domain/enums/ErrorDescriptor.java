package com.yuemo.ai.chat.domain.enums;

/**
 * 错误描述符顶层接口 —— 同构不同域的统一结构。
 *
 * <p>
 * 所有层的错误码（{@link TransportError} / {@link AppError} / {@link ToolResultCode}）都实现此接口，
 * 保证「同构」：共享 {@code code + messageTemplate + retryable} 三个核心字段。
 * </p>
 *
 * <p>
 * 各层可有自己的额外字段（如 {@link TransportError} 和 {@link AppError} 有 {@code httpStatus}，
 * {@link ToolResultCode} 无 {@code httpStatus}），实现「不同域」。消费者通过 instanceof 区分。
 * </p>
 *
 * <p>
 * <b>消费者分层</b>：
 * </p>
 * <ul>
 * <li>传输层（{@link TransportError}）：前端 / 网关 / 运维，HTTP/SSE 连接级错误</li>
 * <li>应用层（{@link AppError}）：前端 / 业务逻辑，HTTP API + SSE 业务事件</li>
 * <li>工具执行层（{@link ToolResultCode}）：LLM + 前端，ToolFailed 结果码</li>
 * </ul>
 *
 * <p>
 * <b>code 命名规范</b>：采用「命名空间前缀 + 全小写下划线」，各层前缀不同，跨层天然不重复：
 * </p>
 * <ul>
 * <li>{@code transport_} —— 传输层（如 {@code transport_unauthenticated}）</li>
 * <li>{@code app_} —— 应用层（如 {@code app_session_not_found}、{@code app_llm_timeout}）</li>
 * <li>{@code tool_} —— 工具执行层（如 {@code tool_success}、{@code tool_execution_failed}）</li>
 * </ul>
 *
 * <p>
 * <b>messageTemplate 消费者</b>：专服务于 LLM（回流到 LLM 上下文做决策）。前端根据 code 渲染文案，不依赖
 * message。messageTemplate 支持 {@code %s} 占位符，通过 {@link #format(Object...)} 填充动态参数。
 * </p>
 */
public interface ErrorDescriptor {

	/** 错误码字符串（带命名空间前缀，如 {@code "tool_execution_failed"}） */
	String code();

	/** 消息模板（支持 {@code %s} 占位符，专服务于 LLM 回流） */
	String messageTemplate();

	/** 是否可重试（给 LLM 决策或客户端决定是否重试） */
	boolean retryable();

	/**
	 * 用动态参数格式化消息模板。
	 * <p>
	 * 模板使用 {@link String#format} 规则（{@code %s} 占位符）。无参数时直接返回模板原文，避免无意义格式化。
	 * </p>
	 * @param args 模板参数，可为 null 或空数组
	 * @return 格式化后的消息
	 */
	default String format(Object... args) {
		return (args == null || args.length == 0) ? messageTemplate() : String.format(messageTemplate(), args);
	}

}
