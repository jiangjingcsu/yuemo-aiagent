package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * Assistant 消息 ID 值对象 —— 升序 branded string，标识 AI 回复的消息。
 * <p>
 * 格式："amsg_" + OrderedId.ascending()，字符串排序即创建时间顺序。
 * </p>
 * <p>
 * 与 {@link PromptMessageId}、{@link CompactionId} 区分：各自消息类型使用各自的 ID 值对象，避免类型混用。
 * </p>
 *
 * @param value ID 字符串，以 "amsg_" 前缀
 */
public record AssistantMessageId(@JsonValue String value) implements Identifier {

	/** Assistant 消息 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("amsg_", "Assistant消息"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public AssistantMessageId {
		DEF.validate(value);
	}

	/** 创建新的 Assistant 消息 ID */
	public static AssistantMessageId create() {
		return new AssistantMessageId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造 Assistant 消息 ID（用于反序列化） */
	@JsonCreator
	public static AssistantMessageId of(String value) {
		return new AssistantMessageId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
