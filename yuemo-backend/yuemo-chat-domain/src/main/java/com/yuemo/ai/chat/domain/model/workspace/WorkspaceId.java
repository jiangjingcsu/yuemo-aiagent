package com.yuemo.ai.chat.domain.model.workspace;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 工作区 ID 值对象。 使用 UUID 保证全局唯一性，封装类型安全，避免原始 String 散落。
 * <p>
 * Jackson 序列化：通过 {@link JsonValue} 将 UUID 序列化为字符串形式（如
 * "550e8400-e29b-41d4-a716-446655440000"），{@link JsonCreator} 接收字符串反序列化。 这样 WorkspaceId 在
 * JSON 中以字符串形式存储，与前端协议一致。
 * </p>
 */
public record WorkspaceId(@JsonValue UUID value) {

	/** 从 UUID 创建 */
	public static WorkspaceId of(UUID value) {
		if (value == null) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		return new WorkspaceId(value);
	}

	/** 从字符串创建 */
	@JsonCreator
	public static WorkspaceId of(String value) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("工作区 ID 不能为空");
		}
		return new WorkspaceId(UUID.fromString(value));
	}

	/** 生成新的随机工作区 ID */
	public static WorkspaceId generate() {
		return new WorkspaceId(UUID.randomUUID());
	}

	@Override
	public String toString() {
		return value.toString();
	}

}
