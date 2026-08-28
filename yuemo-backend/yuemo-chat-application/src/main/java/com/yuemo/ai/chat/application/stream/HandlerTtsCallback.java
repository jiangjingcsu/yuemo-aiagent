package com.yuemo.ai.chat.application.stream;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.TtsSegmentMeta;
import com.yuemo.ai.chat.domain.model.session.event.AudioDelta;
import com.yuemo.ai.chat.domain.model.session.event.AudioEnded;
import com.yuemo.ai.chat.domain.model.session.event.AudioFailed;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.TtsCallback;

import lombok.extern.slf4j.Slf4j;

/**
 * TTS 合成回调实现 —— 将 {@link TtsCallback} 端口回调转换为事件发布。
 * <p>
 * 由 {@link MessageStreamHandler} 在每次 TTS 分段触发时创建一个实例（per-segment），
 * 持有当前 step/turn 的归属标识与事件发布器，把 TTS 合成的异步结果转换为：
 * </p>
 * <ul>
 * <li>{@link #onAudioDelta} → 产出 live {@link AudioDelta} 事件经 {@link EventPublisher} 推送</li>
 * <li>{@link #onAudioEnd} → 直接构造 durable {@code AudioEnded} 事件并立即发布</li>
 * <li>{@link #onAudioFailed} → 直接构造 durable {@code AudioFailed} 事件并立即发布</li>
 * </ul>
 *
 * <p>
 * <b>产出解耦</b>：音频事件是异步技术副作用，不改变 Session 聚合根的 turn/step 状态机，因此本类直接构造并发布事件，
 * <b>不再依赖 Session/Turn 的存活状态</b>（根治「turn 结束后音频事件被丢弃」问题）。turnId/stepId/audioId/segmentId
 * 均在构造时捕获，异步回调到达时即可正常产出事件。
 * </p>
 *
 * <p>
 * <b>事件闭合</b>：每个 {@code AudioStarted} 必须有 {@code AudioEnded} 或 {@code AudioFailed} 闭合，
 * 但 Audio 闭合不受 Step 闭合约束 —— step/turn 终结不等待未完成 TTS，AudioEnded/AudioFailed 可能晚于
 * StepEnded/TurnEnded 产出。本类在 {@code onAudioEnd}/{@code onAudioFailed} 中直接构造事件并立即发布，
 * 确保异步回调产出的 durable 事件及时落盘 + SSE 推送。
 * </p>
 *
 * <p>
 * <b>线程安全</b>：多个 segment 的回调可能并发触发（TTS 合成是异步的），实现方调
 * {@link EventPublisher#publish} 时由 EventBus 内部 per-session ReentrantLock 串行化保证事件顺序。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Requester as TtsRequester
 *     participant Callback as HandlerTtsCallback
 *     participant Publisher as EventPublisher
 *
 *     Requester->>Callback: onAudioDelta(segmentId, chunk)
 *     Callback->>Publisher: publish(AudioDelta, live)
 *
 *     Requester->>Callback: onAudioEnd(segmentId, meta)
 *     Callback->>Publisher: publish(AudioEnded, durable)
 *
 *     Requester->>Callback: onAudioFailed(segmentId, error)
 *     Callback->>Publisher: publish(AudioFailed, durable)
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
final class HandlerTtsCallback implements TtsCallback {

	private final StepId stepId;

	private final AudioId audioId;

	private final SegmentId segmentId;

	private final EventPublisher eventPublisher;

	private final SessionId sessionId;

	private final TurnId turnId;

	/**
	 * 构造 TTS 回调实现。
	 * @param stepId 当前 step 标识
	 * @param audioId 音频流 ID（per-step 独立生成，前端播放聚合键）
	 * @param segmentId 本回调关联的 TTS 分段 ID
	 * @param eventPublisher 事件发布器（推送 live AudioDelta + durable AudioEnded/Failed）
	 * @param sessionId 会话 ID（构造时捕获，避免异步回调时 activeTurn 已清空导致 currentTurnId 返回 null）
	 * @param turnId turn ID（同上，构造时捕获）
	 */
	HandlerTtsCallback(StepId stepId, AudioId audioId, SegmentId segmentId, EventPublisher eventPublisher,
			SessionId sessionId, TurnId turnId) {
		this.stepId = stepId;
		this.audioId = audioId;
		this.segmentId = segmentId;
		this.eventPublisher = eventPublisher;
		this.sessionId = sessionId;
		this.turnId = turnId;
	}

	@Override
	public void onAudioDelta(SegmentId segId, byte[] audioChunk) {
		log.info(
				"[DBG-TTS] onAudioDelta 触发 | sessionId={} | turnId={} | stepId={} | audioId={} | segmentId={} | chunkBytes={}",
				sessionId, turnId, stepId, audioId, segmentId, audioChunk == null ? 0 : audioChunk.length);
		publish(new AudioDelta(sessionId, turnId, stepId, audioId, segmentId, audioChunk, Instant.now()));
	}

	@Override
	public void onAudioEnd(SegmentId segId, TtsSegmentMeta meta) {
		publish(new AudioEnded(sessionId, turnId, stepId, audioId, segmentId, meta, Instant.now()));
	}

	@Override
	public void onAudioFailed(SegmentId segId, ErrorInfo error) {
		publish(new AudioFailed(sessionId, turnId, stepId, audioId, segmentId, error, Instant.now()));
	}

	private void publish(SessionEvent event) {
		eventPublisher.publish(event, sessionId);
	}

}