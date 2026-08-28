package com.yuemo.ai.chat.application.stream;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.TtsSegmentRequest;
import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.tts.TtsSynthesisContext;
import com.yuemo.ai.chat.domain.model.session.event.AudioFailed;
import com.yuemo.ai.chat.domain.model.session.event.AudioStarted;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningDelta;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningStarted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextDelta;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.TextStarted;
import com.yuemo.ai.chat.domain.model.session.identity.AudioId;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SegmentId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

import lombok.extern.slf4j.Slf4j;

/**
 * 消息流式处理器 —— per-step 实例，聚合 LLM 文本/推理增量并编排 TTS 合成。
 * <p>
 * 由 {@code ChatStreamOrchestrator} 在每个 step 启动时创建，step 结束销毁。核心职责：
 * </p>
 * <ul>
 * <li>聚合 text/reasoning delta，产出 live 事件（TextStarted/TextDelta/ReasoningStarted/ReasoningDelta）</li>
 * <li>持有 {@link TtsTriggerPolicy}，在文本累积过程中触发 TTS 分段合成</li>
 * <li>产出 live {@link AudioStarted} 事件，经 {@link HandlerTtsCallback} 回调产出 AudioDelta</li>
 * <li>完成时调领域 {@code complete*} 方法产出 durable 事件（TextEnded/ReasoningEnded）</li>
 * </ul>
 *
 * <p>
 * <b>流式状态不进入领域</b>：{@code textBuffer}/{@code consumedOffset}/{@code segmentSeq} 等运行时状态
 * 由本类持有，{@link Session}/{@code Step} 只接收"完整事实"（{@code completeText}/
 * {@code completeReasoning}）。领域层完全不感知"流式 vs 阻塞"。
 * </p>
 *
 * <p>
 * <b>事件产出双轨</b>：
 * </p>
 * <ul>
 * <li>live 事件（TextStarted/TextDelta/AudioStarted/AudioDelta）由本类直接经
 * {@link EventPublisher#publish} 推送，durable=false 不落盘</li>
 * <li>durable 事件（TextEnded/ReasoningEnded/AudioFailed）由领域命令方法直接返回事件对象，
 * 本类立即调 {@link EventPublisher#publish} 发布，durable=true 落盘 + SSE + 同步通知</li>
 * </ul>
 *
 * <p>
 * <b>TTS 编排</b>：每个 LLM 文本 delta 到达时调 {@link TtsTriggerPolicy#shouldTrigger} 判断是否触发；
 * LLM 输出结束时调 {@link TtsTriggerPolicy#forceTrigger} 强制触发尾部未消费文本。触发后异步发起
 * {@link TtsRequester#synthesize}，不阻塞 LLM 文本流。TTS 失败是降级场景，不阻断文本输出。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["onTextDelta(delta)"] --> B{"textStarted?"}
 *     B -- 否 --> C["生成 textId, publish(TextStarted, live)"]
 *     B -- 是 --> D["publish(TextDelta, live)"]
 *     C --> D
 *     D --> E["textBuffer.append(delta)"]
 *     E --> F["tryTriggerTts()"]
 *     F --> G["policy.shouldTrigger(textBuffer, consumedOffset)"]
 *     G --> H{"命中?"}
 *     H -- 是 --> I["segmentId = SegmentId.of(segmentSeq++)"]
 *     I --> J["publish(AudioStarted, live)"]
 *     J --> K["consumedOffset = seg.newConsumedOffset"]
 *     K --> L["ttsRequester.synthesize(request, HandlerTtsCallback)"]
 *     H -- 否 --> M["返回, 等待下一个 delta"]
 *     L --> M
 *
 *     N["completeText()"] --> O["forceTriggerTts()"]
 *     O --> P{"textStarted?"}
 *     P -- 是 --> Q["session.completeText(stepId, textId, fullText)"]
 *     Q --> R["publish(TextEnded)"]
 *     P -- 否 --> S["无文本输出, 不产出 TextEnded"]
 * ```
 * @formatter:on
 *
 * @author yuemo
 */
@Slf4j
public final class MessageStreamHandler {

	private final Session session;

	private final StepId stepId;

	private final EventPublisher eventPublisher;

	private final TtsTriggerPolicy ttsTriggerPolicy;

	private final TtsRequester ttsRequester;

	/**
	 * 可播报文本处理器 —— 合成前将 TTS 分段的原始文本净化，剥离不可播报内容；净化后为空则跳过该分段。
	 */
	private final TtsTextProcessor ttsTextProcessor;

	/** 构造时捕获的 sessionId，避免异步 TTS 回调时 activeTurn 已清空 */
	private final SessionId sessionId;

	/** 构造时捕获的 turnId，同上 */
	private final TurnId turnId;

	/** TTS 合成上下文（含 workspace/session/turn/step，通过 request 显式传递给异步合成线程） */
	private final TtsSynthesisContext ttsSynthesisContext;

	// ============ 流式状态（不进入领域，step 结束销毁） ============

	private final StringBuilder textBuffer = new StringBuilder();

	private final StringBuilder reasoningBuffer = new StringBuilder();

	/** TTS 已消费的文本偏移量（textBuffer[0..consumedOffset) 已触发 TTS） */
	private int consumedOffset = 0;

	/**
	 * TTS 分段序号（音频流内从 0 起递增）。前端依据其连续性做顺序播放，避免并发合成乱序。 随 audioId 一同在 {@link #reset()}
	 * 时归零（重试后新音频流从 0 重新编号）。
	 */
	private int segmentSeq = 0;

	/**
	 * 音频流 ID（per-step 独立生成）。step 内所有 TTS 分段共享，首次 TTS 触发时懒生成（TTS 关闭时不触发，故为 null）。 与 stepId
	 * 解耦，纯粹作为前端播放聚合键。
	 */
	private AudioId audioId;

	private TextId textId;

	private boolean textStarted = false;

	private ReasoningId reasoningId;

	private boolean reasoningStarted = false;

	/**
	 * 本 step 推理内容对应的 metadata key（首个带内容的推理 chunk 命中）。 随 {@link ReasoningEnded} 持久化，供回传给
	 * LLM 时与解析 key 保持一致（见 {@code ReasoningKeys}）。
	 */
	private String reasoningKey;

	/** 文本段是否已 finalize（防止同一 step 的 onTextComplete 重复触发产出重复 TextEnded） */
	private boolean textCompleted = false;

	/** 推理段是否已 finalize（防止同一 step 的 onReasoningComplete 重复触发产出重复 ReasoningEnded） */
	private boolean reasoningCompleted = false;

	/**
	 * 构造 per-step 消息流式处理器。
	 * <p>
	 * 由 {@code ChatStreamOrchestrator} 在 {@code Session.startStep} 返回 stepId 后创建， 传入 turn
	 * 启动时注入的 TTS 端口实例（由工厂据全局 TTS 开关创建）。
	 * </p>
	 * @param session 会话聚合根（用于调 completeText/completeReasoning 命令方法，命令方法直接返回事件）
	 * @param stepId 当前 step 标识
	 * @param eventPublisher 事件发布器（推送 live + durable 事件）
	 * @param ttsTriggerPolicy TTS 触发策略（TTS 禁用时为 NoOp 实现）
	 * @param ttsRequester TTS 合成请求器（TTS 禁用时为 NoOp 实现）
	 * @param ttsTextProcessor 可播报文本处理器（合成前净化分段文本）
	 * @param ttsSynthesisContext TTS 合成上下文（含 workspace/session/turn/step，通过 request
	 * 显式传递给异步合成线程）
	 * @throws IllegalStateException 无进行中的 turn 时抛出（无法获取 turnId）
	 */
	public MessageStreamHandler(Session session, StepId stepId, EventPublisher eventPublisher,
			TtsTriggerPolicy ttsTriggerPolicy, TtsRequester ttsRequester, TtsTextProcessor ttsTextProcessor,
			TtsSynthesisContext ttsSynthesisContext) {
		this.session = Objects.requireNonNull(session, "session 不能为空");
		this.stepId = Objects.requireNonNull(stepId, "stepId 不能为空");
		this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher 不能为空");
		this.ttsTriggerPolicy = Objects.requireNonNull(ttsTriggerPolicy, "ttsTriggerPolicy 不能为空");
		this.ttsRequester = Objects.requireNonNull(ttsRequester, "ttsRequester 不能为空");
		this.ttsTextProcessor = Objects.requireNonNull(ttsTextProcessor, "ttsTextProcessor 不能为空");
		this.ttsSynthesisContext = Objects.requireNonNull(ttsSynthesisContext, "ttsSynthesisContext 不能为空");
		this.sessionId = session.id();
		this.turnId = session.currentTurnId();
		if (this.turnId == null) {
			throw new IllegalStateException("无进行中的 turn，无法创建 MessageStreamHandler");
		}
	}

	// ============ chunk 入口（由 advisor 经 StreamCallbacks 调用） ============

	/**
	 * 文本流式增量入口。
	 * <p>
	 * 首次调用时生成 {@link TextId} 并产出 {@link TextStarted}（live）事件； 每次产出
	 * {@link TextDelta}（live）事件；累积到 {@code textBuffer} 后触发 TTS 判断。
	 * </p>
	 * @param delta LLM 文本增量（非 null，允许空字符串）
	 */
	public void onTextDelta(String delta) {
		Objects.requireNonNull(delta, "delta 不能为空");
		if (!textStarted) {
			textId = TextId.create();
			publish(new TextStarted(sessionId, turnId, stepId, textId, Instant.now()));
			textStarted = true;
		}
		publish(new TextDelta(sessionId, turnId, stepId, textId, delta, Instant.now()));
		textBuffer.append(delta);
		tryTriggerTts();
	}

	/**
	 * 推理流式增量入口。
	 * <p>
	 * 首次调用时生成 {@link ReasoningId} 并产出 {@link ReasoningStarted}（live）事件； 每次产出
	 * {@link ReasoningDelta}（live）事件；累积到 {@code reasoningBuffer}。
	 * </p>
	 * <p>
	 * 推理文本不触发 TTS —— TTS 只针对正文输出，推理内容不合成音频。
	 * </p>
	 * @param reasoningKey 本推理 chunk 对应的 metadata key（首个带内容 chunk 决定本段 key，可为 null）
	 * @param delta LLM 推理增量（非 null，允许空字符串）
	 */
	public void onReasoningDelta(String reasoningKey, String delta) {
		Objects.requireNonNull(delta, "delta 不能为空");
		if (this.reasoningKey == null && reasoningKey != null) {
			this.reasoningKey = reasoningKey;
		}
		if (!reasoningStarted) {
			reasoningId = ReasoningId.create();
			publish(new ReasoningStarted(sessionId, turnId, stepId, reasoningId, Instant.now()));
			reasoningStarted = true;
		}
		publish(new ReasoningDelta(sessionId, turnId, stepId, reasoningId, delta, Instant.now()));
		reasoningBuffer.append(delta);
	}

	// ============ 完成入口（由 advisor 在 step 输出结束时调用） ============

	/**
	 * 文本输出完成。
	 * <p>
	 * 先强制触发尾部未消费文本的 TTS（异步发起，不等待），再调 {@link Session#completeText} 产出
	 * {@code TextEnded}（durable）事件并立即发布。若 step 内无文本输出（{@code textStarted=false}）， 不产出
	 * TextEnded。
	 * </p>
	 * <p>
	 * <b>step 终结不等待 TTS</b>：forceTrigger 异步发起 TTS 后立即产出 TextEnded， AudioEnded/AudioFailed
	 * 可能晚于 StepEnded 产出（Audio 闭合不受 Step 闭合约束）。
	 * </p>
	 */
	public void completeText() {
		if (textCompleted) {
			return;
		}
		textCompleted = true;
		forceTriggerTts();
		if (textStarted) {
			TextEnded event = session.completeText(stepId, textId, textBuffer.toString());
			publish(event);
		}
	}

	/**
	 * 推理输出完成。
	 * <p>
	 * 调 {@link Session#completeReasoning} 产出 {@code ReasoningEnded}（durable）事件并立即发布。 若
	 * step 内无推理输出（ {@code reasoningStarted=false}），不产出 ReasoningEnded。
	 * </p>
	 */
	public void completeReasoning() {
		if (reasoningCompleted) {
			return;
		}
		reasoningCompleted = true;
		if (reasoningStarted) {
			ReasoningEnded event = session.completeReasoning(stepId, reasoningId, reasoningKey,
					reasoningBuffer.toString());
			publish(event);
		}
	}

	// ============ 流式重置（LLM 重试时调用） ============

	/**
	 * 重置流式状态（LLM 调用可重试错误时触发）。
	 * <p>
	 * 清空不完整的 text/reasoning 缓冲，重置 textId/reasoningId 与 TTS 状态，使重试后 LLM 推新 chunk 时 重新创建新
	 * ID，避免内容重复。不推送 TextEnded/ReasoningEnded（不完整内容不应 finalize）。
	 * </p>
	 * <p>
	 * 由 {@code StreamCallbacks.onStreamReset} 经 {@code OrchestratorStreamCallbacks} 调用，
	 * {@code LlmRetryStreamAdvisor} 在可重试错误时触发。 step 不终结，仍由重试成功后的正常流程或最终
	 * {@code onStepFail} 终结。
	 * </p>
	 */
	public void reset() {
		textBuffer.setLength(0);
		reasoningBuffer.setLength(0);
		textId = null;
		textStarted = false;
		textCompleted = false;
		reasoningId = null;
		reasoningStarted = false;
		reasoningCompleted = false;
		consumedOffset = 0;
		// 重试后重新生成音频流 ID，避免重试内容与上次已消费内容混入同一音频流
		audioId = null;
		// 新音频流从 0 重新编号分段序号
		segmentSeq = 0;
	}

	// ============ TTS 触发（Handler 内聚） ============

	/**
	 * 尝试触发 TTS —— 调 {@link TtsTriggerPolicy#shouldTrigger} 判断当前文本缓冲是否达到触发条件。
	 * <p>
	 * 命中时产出 {@link AudioStarted}（live）事件，更新 {@code consumedOffset}， 异步发起
	 * {@link TtsRequester#synthesize}（不阻塞 LLM 文本流）。
	 * </p>
	 */
	private void tryTriggerTts() {
		Optional<TtsSegment> seg = ttsTriggerPolicy.shouldTrigger(textBuffer.toString(), consumedOffset);
		seg.ifPresent(this::triggerTtsSegment);
	}

	/**
	 * 强制触发尾部 TTS —— 调 {@link TtsTriggerPolicy#forceTrigger} 将未消费的尾部文本作为最后一个分段触发。
	 * <p>
	 * 由 {@link #completeText()} 在 LLM 输出结束时调用。无剩余文本时不触发。
	 * </p>
	 */
	private void forceTriggerTts() {
		Optional<TtsSegment> seg = ttsTriggerPolicy.forceTrigger(textBuffer.toString(), consumedOffset);
		seg.ifPresent(this::triggerTtsSegment);
	}

	/**
	 * 执行一次 TTS 分段触发：产出 AudioStarted + 发起异步合成。
	 * <p>
	 * 合成前先经 {@link TtsTextProcessor} 净化分段文本，剥离不可播报内容（代码块/URL/LaTeX/emoji 等）。
	 * 净化后无可播报内容时优雅跳过该分段（不产 AudioStarted、不合成、不报错），但照常推进 consumedOffset， 避免后续反复处理同一段；跳过发生在
	 * AudioStarted 之前，保证事件闭合（无 AudioStarted 悬空）。
	 * </p>
	 * @param seg TTS 分段（含待合成文本与新的 consumedOffset）
	 */
	private void triggerTtsSegment(TtsSegment seg) {
		String speakable = ttsTextProcessor.extractSpeakableText(seg.text());
		if (speakable.isEmpty()) {
			log.debug("[MessageStreamHandler] TTS 片段无可播报内容，跳过 | stepId={} | segmentText=[{}]", stepId, seg.text());
			consumedOffset = seg.newConsumedOffset();
			return;
		}
		// audioId per-step 懒生成：首次 TTS 触发时创建，step 内所有分段共享（构造时捕获，供异步回调直接构造事件）
		if (audioId == null) {
			audioId = AudioId.create();
		}
		SegmentId segmentId = SegmentId.of(segmentSeq++);
		publish(new AudioStarted(sessionId, turnId, stepId, audioId, segmentId, speakable, ttsRequester.audioFormat(),
				Instant.now()));
		consumedOffset = seg.newConsumedOffset();
		TtsSegmentRequest request = new TtsSegmentRequest(segmentId, speakable, ttsSynthesisContext);
		try {
			HandlerTtsCallback callback = new HandlerTtsCallback(stepId, audioId, segmentId, eventPublisher, sessionId,
					turnId);
			ttsRequester.synthesize(request, callback);
		}
		catch (Exception e) {
			log.error("[MessageStreamHandler] TTS 合成发起失败 | stepId={} | segmentId={} | error={}", stepId, segmentId,
					e.getMessage(), e);
			ErrorInfo error = new ErrorInfo("TTS 合成发起失败: " + e.getMessage(), "tts_synthesis_failed", null);
			// 兜底路径：音频事件与 turn/step 生命周期解耦，直接构造 AudioFailed 发布，不再依赖 Session/Turn
			AudioFailed event = new AudioFailed(sessionId, turnId, stepId, audioId, segmentId, error, Instant.now());
			publish(event);
		}
	}

	// ============ 事件发布 ============

	/**
	 * 发布单个事件到 EventPublisher（durable 标志决定落盘）。
	 * @param event 会话事件
	 */
	private void publish(SessionEvent event) {
		eventPublisher.publish(event, sessionId);
	}

}
