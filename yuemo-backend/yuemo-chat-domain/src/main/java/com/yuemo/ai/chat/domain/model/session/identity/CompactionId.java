package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 压缩消息 ID 值对象 —— 升序 branded string，标识上下文压缩产生的摘要消息。
 * <p>
 * 格式："cmsg_" + OrderedId.ascending()，字符串排序即创建时间顺序。
 * </p>
 * <p>
 * 与 {@link PromptMessageId}、{@link AssistantMessageId} 区分：压缩消息是独立的
 * 消息类型（CompactionMessage），其 ID 不应与用户消息 / Assistant 消息混用 MessageId 类型。
 * </p>
 *
 * @param value ID 字符串，以 "cmsg_" 前缀
 */
public record CompactionId(@JsonValue String value) implements Identifier {

	/** 压缩消息 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("cmsg_", "压缩消息"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public CompactionId {
		DEF.validate(value);
	}

	/** 创建新的压缩消息 ID */
	public static CompactionId create() {
		return new CompactionId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造压缩消息 ID（用于反序列化） */
	@JsonCreator
	public static CompactionId of(String value) {
		return new CompactionId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}
