package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 询问 ID 值对象 —— 标识一次用户询问（权限询问 / 用户问题询问）。
 * <p>
 * 与其他 {@link Identifier} 子类一致，注册前缀 "ask_" 并做前缀校验，格式为 "ask_" + {@link OrderedId}。 统一
 * branded 风格，便于日志定位与前端态识别。
 * </p>
 *
 * @param value ID 字符串，以 "ask_" 前缀
 */
public record AskId(@JsonValue String value) implements Identifier {

	/** 询问 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("ask_", "询问"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public AskId {
		DEF.validate(value);
	}

	/** 创建新的询问 ID */
	public static AskId create() {
		return new AskId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造询问 ID（用于反序列化） */
	@JsonCreator
	public static AskId of(String value) {
		return new AskId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
