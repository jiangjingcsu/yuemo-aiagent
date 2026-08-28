package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 事件 ID 值对象 —— 升序 branded string。
 * <p>
 * 格式："evt_" + OrderedId.ascending()，字符串排序即事件发生时间顺序， 用于领域事件按时间正序回放。
 * </p>
 *
 * @param value ID 字符串，以 "evt_" 前缀
 */
public record EventId(@JsonValue String value) implements Identifier {

	/** 事件 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("evt_", "事件"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public EventId {
		DEF.validate(value);
	}

	/** 创建新的事件 ID */
	public static EventId create() {
		return new EventId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造事件 ID（用于反序列化） */
	@JsonCreator
	public static EventId of(String value) {
		return new EventId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
