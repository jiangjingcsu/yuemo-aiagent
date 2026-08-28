package com.yuemo.ai.chat.domain.model.session;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 会话状态枚举。
 * <p>
 * 对齐 opencode 的 Session.status，表示会话生命周期状态。
 * </p>
 */
public enum SessionStatus {

	ACTIVE("active", "活跃"), ARCHIVED("archived", "已归档");

	private final String code;

	private final String desc;

	SessionStatus(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	public static SessionStatus fromCode(String code) {
		if (code == null) {
			return null;
		}
		for (SessionStatus status : values()) {
			if (status.code.equals(code)) {
				return status;
			}
		}
		throw new IllegalArgumentException("未知的会话状态: " + code);
	}

}
