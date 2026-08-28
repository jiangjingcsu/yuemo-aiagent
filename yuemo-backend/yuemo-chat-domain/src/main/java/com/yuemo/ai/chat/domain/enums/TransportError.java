package com.yuemo.ai.chat.domain.enums;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 传输层错误码 —— HTTP/SSE 连接级错误。
 *
 * <p>
 * 消费者：前端 / 网关 / 运维。场景：连接认证失败、服务不可用、SSE 连接断开等。
 * </p>
 *
 * <p>
 * <b>特有字段</b>：{@code httpStatus} —— 映射到 HTTP 状态码（供 GlobalExceptionHandler 使用）。
 * </p>
 *
 * <p>
 * <b>唯一性校验</b>：static 块在类加载时严格校验 code 唯一，重复立即抛 {@link IllegalStateException}（快速失败）。
 * </p>
 */
public enum TransportError implements ErrorDescriptor {

	/** 未认证（401） */
	UNAUTHENTICATED("transport_unauthenticated", "未认证", false, 401),

	/** 服务不可用（503，可重试） */
	SERVICE_UNAVAILABLE("transport_service_unavailable", "服务不可用", true, 503),

	/** SSE 连接断开（502，可重试） */
	SSE_CONNECTION_CLOSED("transport_sse_connection_closed", "SSE 连接断开", true, 502),

	;

	private static final Map<String, TransportError> CODE_MAP;

	static {
		Map<String, TransportError> map = new HashMap<>();
		for (TransportError ec : values()) {
			TransportError existing = map.put(ec.code(), ec);
			if (existing != null) {
				throw new IllegalStateException("TransportError code 重复: '" + ec.code() + "' 同时被 " + existing.name()
						+ " 和 " + ec.name() + " 使用");
			}
		}
		CODE_MAP = Collections.unmodifiableMap(map);
	}

	private final String code;

	private final String messageTemplate;

	private final boolean retryable;

	private final int httpStatus;

	TransportError(String code, String messageTemplate, boolean retryable, int httpStatus) {
		this.code = code;
		this.messageTemplate = messageTemplate;
		this.retryable = retryable;
		this.httpStatus = httpStatus;
	}

	@Override
	@JsonValue
	public String code() {
		return code;
	}

	@Override
	public String messageTemplate() {
		return messageTemplate;
	}

	@Override
	public boolean retryable() {
		return retryable;
	}

	/** 传输层特有：HTTP 状态码 */
	public int httpStatus() {
		return httpStatus;
	}

	@JsonCreator
	public static TransportError fromCode(String code) {
		TransportError ec = CODE_MAP.get(code);
		if (ec == null) {
			throw new IllegalArgumentException("未知的 TransportError 编码: " + code);
		}
		return ec;
	}

	/**
	 * 启动期自检：暴露所有已注册的 code 供测试或诊断使用。
	 * <p>
	 * ponytail: 仅用于 {@code TransportErrorTest} 验证唯一性时的辅助读取，运行时无业务调用方。
	 * </p>
	 */
	public static Map<String, TransportError> codeMap() {
		return CODE_MAP;
	}

}
