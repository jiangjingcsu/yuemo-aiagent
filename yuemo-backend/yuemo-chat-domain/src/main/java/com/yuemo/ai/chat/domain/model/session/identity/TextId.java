package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 文本片段 ID 值对象 —— 升序 branded string。
 * <p>
 * 格式："txt_" + OrderedId.ascending()，字符串排序即片段生成时间顺序， 用于流式响应中文本片段按序组装。
 * </p>
 *
 * @param value ID 字符串，以 "txt_" 前缀
 */
public record TextId(@JsonValue String value) implements Identifier {

	/** 文本片段 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("txt_", "文本片段"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public TextId {
		DEF.validate(value);
	}

	/** 创建新的文本片段 ID */
	public static TextId create() {
		return new TextId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造文本片段 ID（用于反序列化） */
	@JsonCreator
	public static TextId of(String value) {
		return new TextId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
