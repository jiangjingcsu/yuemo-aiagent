package com.yuemo.ai.chat.domain.model.session.message;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 上下文压缩消息 -- compaction 产生的摘要。
 * <p>
 * turn=message 模型下归属到 turn：
 * </p>
 * <ul>
 * <li>自动压缩（{@code reason=auto}）：turnId = 触发压缩的当前 turn 的 turnId，与该 turn 的
 * {@link AssistantMessage} 共享同一 turnId</li>
 * <li>手动压缩（{@code reason=manual}）：作为独立 turn，turnId 独立生成（"turn_" 前缀）</li>
 * </ul>
 *
 * @param id 压缩消息 ID（"cmsg_" 前缀，消息自身唯一标识）
 * @param turnId 归属的 turn ID（"turn_" 前缀）
 * @param createdAt 创建时间
 * @param reason 压缩原因（"auto" 或 "manual"）
 * @param summary 压缩摘要文本
 * @param tailStartSeq 近端消息段第一条消息的源事件 seq，null 表示 recent 为空
 */
@JsonTypeName(SessionMessage.COMPACTION)
public record CompactionMessage(CompactionId id, TurnId turnId, Instant createdAt, String reason, String summary,
		Long tailStartSeq) implements SessionMessage {
}
