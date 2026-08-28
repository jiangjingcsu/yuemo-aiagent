package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 推理片段 ID 值对象 —— 升序 branded string。
 * <p>
 * 格式："rsn_" + OrderedId.ascending()，字符串排序即推理片段生成时间顺序， 用于流式响应中推理片段按序组装。
 * </p>
 *
 * @param value ID 字符串，以 "rsn_" 前缀
 */
public record ReasoningId(@JsonValue String value) implements Identifier {

	/** 推理片段 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("rsn_", "推理片段"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public ReasoningId {
		DEF.validate(value);
	}

	/** 创建新的推理片段 ID */
	public static ReasoningId create() {
		return new ReasoningId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造推理片段 ID（用于反序列化） */
	@JsonCreator
	public static ReasoningId of(String value) {
		return new ReasoningId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
