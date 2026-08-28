package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;

import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：上下文压缩失败。
 * <p>
 * type: session.next.compaction.failed, durable: true
 * </p>
 * <p>
 * 与 {@link CompactionStarted} 配对使用：手动压缩触发后先发 CompactionStarted（durable）， 压缩失败时发本事件
 * 闭合语义，避免事件流中残留孤立的 CompactionStarted。 与 {@link CompactionEnded} 互斥（成功走 Ended， 失败走
 * Failed）。
 * </p>
 * <p>
 * 触发场景：
 * </p>
 * <ul>
 * <li>手动压缩时无内容可压缩（summary 为空，对话过短）—— 错误码 {@code compact_skipped}</li>
 * <li>压缩执行抛异常 —— 错误码 {@code compact_failed}</li>
 * </ul>
 *
 * @param turnId 所属 turn 的 ID（手动压缩=独立生成的 turnId，与 CompactionStarted 携带的 turnId 一致）
 * @param compactionId 压缩消息自身的 ID（与 CompactionStarted 携带的 compactionId 一致）
 * @param reason 压缩原因（与 CompactionStarted 携带的 reason 一致）
 * @param error 失败错误信息（携带字符串错误码）
 */
@SessionEventType(SessionEventTypes.COMPACTION_FAILED)
public record CompactionFailed(SessionId sessionId, TurnId turnId, CompactionId compactionId, String reason,
		ErrorInfo error, Instant timestamp) implements SessionEvent {

	public CompactionFailed {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(compactionId, "compactionId");
		EventValidations.requireNonBlank(reason, "reason");
		EventValidations.requireNonNull(error, "error");
		EventValidations.requireNonNull(timestamp, "timestamp");
	}
}
