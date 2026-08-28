package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * Turn ID 值对象 —— 升序 branded string。
 * <p>
 * 格式："turn_" + OrderedId.ascending()，字符串排序即 turn 创建时间顺序。 一个 turn = 一个用户消息 + AI 对该消息的所有回答。
 * </p>
 *
 * @param value ID 字符串，以 "turn_" 前缀
 */
public record TurnId(@JsonValue String value) implements Identifier {

	/** Turn ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("turn_", "Turn"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public TurnId {
		DEF.validate(value);
	}

	/** 创建新的 turn ID */
	public static TurnId create() {
		return new TurnId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造 turn ID（用于反序列化） */
	@JsonCreator
	public static TurnId of(String value) {
		return new TurnId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
