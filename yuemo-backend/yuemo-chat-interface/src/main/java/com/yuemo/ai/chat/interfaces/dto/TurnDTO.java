package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.AssistantMessage;
import com.yuemo.ai.chat.domain.model.session.message.CompactionMessage;
import com.yuemo.ai.chat.domain.model.session.message.UserMessage;

/**
 * Turn DTO —— 一次用户输入 + 一次 AI 回复的聚合视图。
 * <p>
 * turn=message 模型：一个 turn = 同 turnId 的所有 SessionMessage 聚合。前端按 turn 渲染对话流， 一个 turn 内的
 * user/assistant/compaction 一起显示。
 * </p>
 *
 * @param turnId turn 唯一标识（独立生成，"turn_" 前缀；所有同 turnId 的消息归为一个 turn）
 * @param user 触发该 turn 的用户消息，可 null（手动压缩 turn 无用户输入）
 * @param assistant 该 turn 的 AI 回复消息，可 null（手动压缩 turn 无 AI 回复；turn 进行中尚无）
 * @param compaction 该 turn 内的压缩消息列表（自动压缩 0~N 条；手动压缩 1 条），不可空
 * @param lastSeq 该 turn 最后一条消息的 durable seq，前端据此与 SSE 增量衔接
 */
public record TurnDTO(TurnId turnId, UserMessage user, AssistantMessage assistant, List<CompactionMessage> compaction,
		long lastSeq) {

	public TurnDTO {
		if (turnId == null) {
			throw new IllegalArgumentException("turnId 不能为空");
		}
		compaction = compaction == null ? List.of() : List.copyOf(compaction);
	}

}
