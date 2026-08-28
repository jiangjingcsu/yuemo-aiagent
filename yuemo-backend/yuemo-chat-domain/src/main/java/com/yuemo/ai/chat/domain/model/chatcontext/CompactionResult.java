package com.yuemo.ai.chat.domain.model.chatcontext;

import java.util.List;

/**
 * 压缩结果值对象。
 * <p>
 * 压缩内核 {@code ContextCompactor} 的输出，包含生成的摘要文本和保留的近期消息。 调用方据此构造 {@code CompactionEnded}
 * 事件或重组 {@code MessageStore.messages}。
 * </p>
 *
 * @param summary 压缩后的完整摘要文本（空字符串表示无可压缩内容）
 * @param recentMessages 保留的近期消息列表（压缩器切分后的近端段，类型与 LLM 视图一致）
 * @param recentTokens 保留的近期消息 token 总数
 */
public record CompactionResult(String summary, List<ChatContextMessage> recentMessages, long recentTokens) {

	public CompactionResult {
		if (summary == null) {
			summary = "";
		}
		if (recentMessages == null) {
			recentMessages = List.of();
		}
		else {
			recentMessages = List.copyOf(recentMessages);
		}
	}

}
