package com.yuemo.ai.chat.domain.model.session.message;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 用户消息 -- 用户输入的 prompt。
 *
 * @param id 消息 ID（"msg_" 前缀，消息自身唯一标识）
 * @param turnId 归属的 turn ID（"turn_" 前缀）
 * @param createdAt 创建时间
 * @param text 用户输入文本
 * @param files 附件文件列表，可 null
 * @param agents 指定的 agent 列表，可 null
 * @param media 用户消息携带的图片附件列表（{@link MediaRef}），空 List 表示无附件；null 时由 compact 构造器兜底为空 List
 */
@JsonTypeName(SessionMessage.USER)
public record UserMessage(PromptMessageId id, TurnId turnId, Instant createdAt, String text, List<String> files,
		List<String> agents, List<MediaRef> media) implements SessionMessage {

	public UserMessage {
		// 旧事件反序列化时 media 字段可能缺失（null），兜底为空列表
		media = media == null ? List.of() : List.copyOf(media);
	}
}
