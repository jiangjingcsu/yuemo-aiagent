package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * Step ID 值对象 —— 升序 branded string，标识 Turn 内的一次 LLM 调用步骤。
 * <p>
 * 格式："step_" + OrderedId.ascending()，字符串排序即 step 创建时间顺序。 一个 Turn 可含多个
 * Step（多轮工具调用循环），stepId 用于把 step 内的 TextDelta/ToolStarted 等事件路由到 turn builder 内正确的
 * content 块。
 * </p>
 * <p>
 * 与 MessageId 解耦：stepId 标识一次 LLM 调用步骤（step 级事件路由 key）， messageId 标识一条消息（userMessageId /
 * assistantMessageId / compactionMessageId）。 二者是不同的概念，不应混用类型。
 * </p>
 *
 * @param value ID 字符串，以 "step_" 前缀
 */
public record StepId(@JsonValue String value) implements Identifier {

	/** step ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("step_", "Step"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public StepId {
		DEF.validate(value);
	}

	/** 创建新的 step ID */
	public static StepId create() {
		return new StepId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造 step ID（用于反序列化） */
	@JsonCreator
	public static StepId of(String value) {
		return new StepId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}