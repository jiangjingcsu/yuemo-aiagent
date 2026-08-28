package com.yuemo.ai.chat.domain.model.session.identity;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.yuemo.ai.chat.domain.model.shared.OrderedId;

/**
 * 音频流 ID 值对象 —— 升序 branded string，per-step 独立生成，唯一标识一个 step 的音频播放流。
 * <p>
 * 格式："aud_" + OrderedId.ascending()。一个 step 对应唯一一个 audioId，step 内所有 TTS 分段共享该
 * audioId，区分分段用 {@link SegmentId}。
 * </p>
 * <p>
 * 与 {@link StepId} 解耦：audioId 纯粹作为前端播放聚合键，不依赖 step 身份；stepId/turnId 仍作为音频事件的 独立归属字段透传。TTS
 * 关闭时不产生音频事件，故不生成 audioId。
 * </p>
 *
 * @param value ID 字符串，以 "aud_" 前缀
 */
public record AudioId(@JsonValue String value) implements Identifier {

	/** 音频流 ID 身份定义（类加载时注册到 IdPrefixRegistry 做前缀唯一性校验） */
	private static final IdDefinition DEF = IdPrefixRegistry.register(new IdDefinition("aud_", "音频流"));

	/** 紧凑构造器：所有构造路径（new / of / Jackson）的统一校验关口 */
	public AudioId {
		DEF.validate(value);
	}

	/** 创建新的音频流 ID */
	public static AudioId create() {
		return new AudioId(DEF.compose(OrderedId.ascending()));
	}

	/** 从字符串构造音频流 ID（用于反序列化） */
	@JsonCreator
	public static AudioId of(String value) {
		return new AudioId(value);
	}

	@Override
	public String toString() {
		return value;
	}
}