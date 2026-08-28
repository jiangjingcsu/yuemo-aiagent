package com.yuemo.ai.chat.interfaces.dto;

/**
 * 健康检查响应 DTO。
 *
 * @param status 服务状态（up 表示可用）
 */
public record HealthResponse(String status) {

	/** 健康状态协议常量（对齐 Kubernetes liveness probe / Spring actuator 风格） */
	private static final String STATUS_UP = "up";

	/** 默认健康响应（status = "up"） */
	public static HealthResponse up() {
		return new HealthResponse(STATUS_UP);
	}

}
