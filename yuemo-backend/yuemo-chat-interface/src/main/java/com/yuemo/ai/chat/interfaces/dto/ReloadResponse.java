package com.yuemo.ai.chat.interfaces.dto;

import java.time.Instant;

/**
 * reload 操作响应。
 *
 * @param success 是否成功
 * @param resource 刷新的资源类型（models/agents/skills/tools）
 * @param message 描述信息
 * @param timestamp 操作时间戳
 */
public record ReloadResponse(boolean success, String resource, String message, Instant timestamp) {

	/** 构建成功响应 */
	public static ReloadResponse ok(String resource) {
		return new ReloadResponse(true, resource, "reload 完成", Instant.now());
	}

}
