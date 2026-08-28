package com.yuemo.ai.chat.domain.model.shared;

import java.time.Instant;

/**
 * 时间戳组值对象。 封装创建时间和更新时间，提供 touch 方法生成新的更新时间。 不可变对象，touch 返回新实例。
 */
public record Timestamps(Instant createdAt, Instant updatedAt) {

	/** 创建新时间戳，createdAt 和 updatedAt 均为当前时间 */
	public static Timestamps create() {
		Instant now = Instant.now();
		return new Timestamps(now, now);
	}

	/** 从指定创建时间构建 */
	public static Timestamps of(Instant createdAt, Instant updatedAt) {
		if (createdAt == null) {
			throw new IllegalArgumentException("创建时间不能为空");
		}
		return new Timestamps(createdAt, updatedAt == null ? createdAt : updatedAt);
	}

	/** 更新时间戳，返回新实例（原实例不变） */
	public Timestamps touch() {
		return new Timestamps(createdAt, Instant.now());
	}
}
