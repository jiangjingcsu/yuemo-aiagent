package com.yuemo.ai.chat.domain.model.session.message;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonTypeName;

import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;

/**
 * 推理片段 —— assistant 消息中的推理/thinking 内容块。
 *
 * @param id 推理片段 ID，"rsn_" 前缀
 * @param text 推理文本
 * @param startedAt 推理开始时间戳（来自 ReasoningStarted 事件），用于历史回放时计算推理耗时
 * @param endedAt 推理结束时间戳（来自 ReasoningEnded 事件），用于历史回放时计算推理耗时
 */
@JsonTypeName(AssistantContent.REASONING)
public record AssistantReasoning(ReasoningId id, String text, Instant startedAt,
		Instant endedAt) implements AssistantContent {
}
