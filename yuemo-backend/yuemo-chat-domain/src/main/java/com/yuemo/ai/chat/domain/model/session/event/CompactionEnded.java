package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：上下文压缩结束。
 * <p>
 * type: session.next.compaction.ended, durable: true
 * </p>
 *
 * @param turnId 所属 turn 的 ID（自动压缩=当前 turn 的 turnId；手动压缩=独立生成的 turnId）
 * @param stepId 触发压缩的 step 的 ID（自动压缩=当前 step 的 stepId，用于前端把压缩消息嵌入该 step 内容之前；手动压缩=null）
 * @param compactionId 压缩消息自身的 ID（"cmsg_" 前缀）
 * @param reason 压缩原因
 * @param text 压缩后的完整摘要文本
 * @param tailStartSeq 近端消息段第一条消息的源事件 seq（供重启时 loadAfter 定位回放起点）， null 表示 recent 为空（全部进
 * head 摘要）
 * @param timestamp 事件时间戳
 */
@SessionEventType(SessionEventTypes.COMPACTION_ENDED)
public record CompactionEnded(SessionId sessionId, TurnId turnId, StepId stepId, CompactionId compactionId,
		String reason, String text, Long tailStartSeq, Instant timestamp) implements SessionEvent {

	public CompactionEnded {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(compactionId, "compactionId");
		EventValidations.requireNonBlank(reason, "reason");
		EventValidations.requireNonNull(text, "text");
		// tailStartSeq 允许 null（recent 为空时）——注意：原构造器对 recent 有 requireNonNull，现在要改成允许 null
		EventValidations.requireNonNull(timestamp, "timestamp");
		// stepId 允许 null（手动压缩场景无 step 归属）
	}
}
