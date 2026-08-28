package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 会话 ID 值对象 —— 降序 branded string。
 * <p>
 * 格式："ses_" + OrderedId.descending()，字符串排序即创建时间倒序， 用于会话列表查询天然按最近创建顺序展示。
 * </p>
 *
 * @param value ID 字符串，以 "ses_" 前缀
 */
public record SessionId(@JsonValue String value) implements Identifier {

	/** 会话 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("ses_", "会话"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public SessionId {
		DEF.validate(value);
	}

	/** 创建新的会话 ID */
	public static SessionId create() {
		return new SessionId(DEF.compose(OrderedId.descending()));
	}

	/** 从字符串构造会话 ID（用于反序列化） */
	@JsonCreator
	public static SessionId of(String value) {
		return new SessionId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
