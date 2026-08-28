package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 用户消息 ID 值对象 —— 升序 branded string，标识用户输入的消息。
 * <p>
 * 格式："msg_" + OrderedId.ascending()，字符串排序即创建时间顺序， 用于消息列表按时间正序展示。
 * </p>
 * <p>
 * 与 {@link AssistantMessageId}、{@link CompactionId} 区分：各自消息类型使用各自的 ID 值对象，
 * 避免类型混用。{@code msg_} 前缀继承自原 MessageId（用户消息是最常见的消息类型）。
 * </p>
 *
 * @param value ID 字符串，以 "msg_" 前缀
 */
public record PromptMessageId(@JsonValue String value) implements Identifier {

	/** 用户消息 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("msg_", "用户消息"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public PromptMessageId {
		DEF.validate(value);
	}

	/** 创建新的用户消息 ID */
	public static PromptMessageId create() {
		return new PromptMessageId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造用户消息 ID（用于反序列化） */
	@JsonCreator
	public static PromptMessageId of(String value) {
		return new PromptMessageId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
