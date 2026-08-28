package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 文本片段 —— 用户输入消息中的纯文本部分。
 *
 * @param content 文本内容（不可为 null，可为空字符串）
 */
@JsonTypeName(MessagePart.TEXT)
public record TextPart(String content) implements MessagePart {

	public TextPart {
		if (content == null) {
			content = "";
		}
	}

}
