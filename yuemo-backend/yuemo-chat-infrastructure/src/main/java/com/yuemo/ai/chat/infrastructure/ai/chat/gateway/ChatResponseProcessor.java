package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.yuemo.ai.chat.domain.model.session.ReasoningKeys;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningDelta;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningStarted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextDelta;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.TextStarted;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

/**
 * ChatResponse 处理器。
 * <p>
 * 负责从 Spring AI 的 {@link ChatResponse} 中提取文本、推理内容（reasoning）， 并转换为 {@link SessionEvent}
 * 列表返回给调用方。
 * </p>
 * <p>
 * 重构说明：移除了对 Reactor Sink 的直接依赖，改为返回事件列表， 由调用方统一处理事件流。这样可以让所有事件都经过 EventBus 的统一处理。
 * </p>
 * <p>
 * usage/finishReason 的提取已移至 {@link StepMetadataExtractor}（从聚合 response 一次性读取， 而非逐 chunk
 * 累积），本类只负责 chunk 级文本/reasoning 事件投影。
 * </p>
 * <p>
 * <b>reasoning 提取</b>：统一从 {@link AssistantMessage} 的 metadata 中提取
 * {@code reasoningContent}（wire 字段 {@code reasoning_content}，由
 * {@code YuemoOpenAiChatModel.chunkToChatCompletion} 透传到 message._additionalProperties，
 * 流式与非流式路径一致）。兼容 Ollama 等其他 ChatModel 实现可能使用的 key
 * （{@code reasoning_content}/{@code reasoning}/{@code thinking}）。
 * </p>
 */
public final class ChatResponseProcessor {

	private ChatResponseProcessor() {
		// 工具类，禁止实例化
	}

	/**
	 * 处理 ChatResponse，提取文本/reasoning 并返回对应事件列表。
	 * @param response Spring AI ChatResponse
	 * @param textState 文本流状态
	 * @param reasoningState 推理流状态
	 * @return 事件列表（可能为空）
	 */
	public static List<SessionEvent> handleChatResponse(ChatResponse response, TextStreamState textState,
			ReasoningStreamState reasoningState) {

		if (response == null || response.getResult() == null) {
			return List.of();
		}

		List<SessionEvent> events = new ArrayList<>();
		Generation generation = response.getResult();
		AssistantMessage output = generation.getOutput();

		// 提取文本
		String text = output.getText();
		// ponytail: 这里只做空检查，不能用 isBlank 跳过纯空白 chunk。
		// LLM 流式输出时常把段落分隔符 "\n\n" 作为独立 chunk 发出，
		// 用 isBlank 会把它们全部误杀，导致 TextEnded.text 丢失换行符，
		// markdown 渲染时无法识别段落/标题/列表结构，显示为一整段文字。
		// 若需避免纯 padding 进入 LLM 视图 messages 数组，应在 MessageStore 层过滤，
		// 而非在 chunk 级别处理（chunk 级过滤会同时影响流式 UI）。
		if (text != null && !text.isEmpty()) {
			// text 通道：reasoning 走 metadata（见下方 extractReasoning），text 不再含 <yuemo_think>
			// 标记。
			// ponytail: chunk 类型从 reasoning 切到 text 时，主动收尾 reasoning 流推 ReasoningEnded。
			// 主流思考模型 (DeepSeek/Qwen3/Kimi/GLM/o1) 均为「先 reasoning 后 text」单向切换，
			// 不会交替输出，故只需在此方向检测切换、无需反向检测（text→reasoning 不会发生）。
			// doOnComplete/doOnError 仍保留作兜底（见 SessionEventStreamAdvisor）。
			// 天花板：若未来出现真交替模型，需补反向检测 + 多段 reasoning/text 支持。
			events.addAll(reasoningState.endIfNeeded());
			events.addAll(textState.appendChunk(text));
		}

		// 提取 reasoning（统一从 metadata 获取，流式/非流式路径一致，key 与内容成对返回见 ReasoningKeys）
		ReasoningKeys.ReasoningExtraction reasoning = extractReasoning(output);
		if (reasoning.hasContent()) {
			events.addAll(reasoningState.appendChunk(reasoning.key(), reasoning.content()));
		}

		return events;
	}

	/**
	 * 从 AssistantMessage 的 metadata 中提取 reasoning（key + 内容成对返回）。
	 * <p>
	 * 复用 {@link ReasoningKeys} 的候选解析：优先驼峰 key
	 * {@code reasoningContent}（YuemoOpenAiChatModel 标准，wire 字段是
	 * {@code reasoning_content}），兼容 {@code reasoning_content}/{@code reasoning}/
	 * {@code thinking}。解析命中的 key 随内容一并返回，供全链路以同一 key 回传给 LLM（不硬编码）。
	 * </p>
	 * @param output Assistant 消息
	 * @return {key, content}；无推理时 key 与 content 均为 null
	 */
	private static ReasoningKeys.ReasoningExtraction extractReasoning(AssistantMessage output) {
		// Spring AI AssistantMessage.getMetadata() 保证返回非 null Map
		return ReasoningKeys.extract(output.getMetadata());
	}

	// ============ chunk delta 提取（供 StreamCallbacks 转发） ============

	/**
	 * 从 ChatResponse 提取的 chunk 增量（文本 + 推理），不含事件语义。
	 * <p>
	 * 供 {@link SessionEventStreamAdvisor} 经 {@link StreamCallbacks} 转发到 application 层使用。
	 * 与 {@link #handleChatResponse} 的区别：本结构只承载原始 delta 字符串，不创建事件、不维护流状态。
	 * </p>
	 *
	 * @param text 文本增量，可能为 null 或空串
	 * @param reasoningKey 推理增量对应的 metadata key，可能为 null（无推理或 content 为空时段）
	 * @param reasoning 推理增量，可能为 null 或空串
	 */
	public record ChunkDelta(String text, String reasoningKey, String reasoning) {
		/** 是否有文本增量（非 null 且非空） */
		public boolean hasText() {
			return text != null && !text.isEmpty();
		}

		/** 是否有推理增量（key 与内容均非 null 且内容非空） */
		public boolean hasReasoning() {
			return reasoningKey != null && reasoning != null && !reasoning.isEmpty();
		}

	}

	/**
	 * 从 ChatResponse 提取文本与推理增量（不创建事件，仅返回原始 delta 字符串）。
	 * <p>
	 * 提取逻辑与 {@link #handleChatResponse} 一致（含 {@code reasoning_content} 等扩展字段解析），
	 * 但不维护流状态、不产出事 件、不处理 reasoning→text 切换（切换检测由 application 层 MessageStreamHandler 内聚）。
	 * 供 {@link SessionEventStreamAdvisor} 经 {@link StreamCallbacks#onTextDelta} /
	 * {@link StreamCallbacks#onReasoningDelta} 转发到 application 层的场景使用。
	 * </p>
	 * @param response Spring AI ChatResponse
	 * @return chunk 增量（text/reasoning 可能为 null 或空串）
	 */
	public static ChunkDelta extractDelta(ChatResponse response) {
		if (response == null || response.getResult() == null) {
			return new ChunkDelta(null, null, null);
		}
		Generation generation = response.getResult();
		AssistantMessage output = generation.getOutput();
		String text = output.getText();
		ReasoningKeys.ReasoningExtraction reasoning = extractReasoning(output);
		return new ChunkDelta(text, reasoning.key(), reasoning.content());
	}

	// ============ 流状态管理类 ============

	/**
	 * 文本流状态管理。
	 * <p>
	 * 维护当前文本段的 ID 和累积缓冲，在首个 chunk 时创建 {@link TextStarted}， 后续创建 {@link TextDelta}。
	 * </p>
	 */
	public static class TextStreamState {

		private final SessionId sessionId;

		private final TurnId turnId;

		private final StepId stepId;

		private TextId textId;

		private final StringBuilder buffer = new StringBuilder();

		public TextStreamState(SessionId sessionId, TurnId turnId, StepId stepId) {
			this.sessionId = sessionId;
			this.turnId = turnId;
			this.stepId = stepId;
		}

		/**
		 * 追加文本块，返回产生的事件列表。
		 * @param chunk 文本块
		 * @return 事件列表（首个 chunk 返回 [TextStarted, TextDelta]，后续返回 [TextDelta]）
		 */
		public List<SessionEvent> appendChunk(String chunk) {
			List<SessionEvent> events = new ArrayList<>();
			if (textId == null) {
				// 首个 chunk → TextStarted
				textId = TextId.create();
				events.add(new TextStarted(sessionId, turnId, stepId, textId, Instant.now()));
			}
			buffer.append(chunk);
			events.add(new TextDelta(sessionId, turnId, stepId, textId, chunk, Instant.now()));
			return events;
		}

		/**
		 * 结束文本段，返回 TextEnded 事件。
		 * @return 事件列表（如果有活跃文本段，返回 [TextEnded]，否则返回空列表）
		 */
		public List<SessionEvent> endIfNeeded() {
			if (textId != null) {
				List<SessionEvent> events = new ArrayList<>();
				events.add(new TextEnded(sessionId, turnId, stepId, textId, buffer.toString(), Instant.now()));
				textId = null;
				return events;
			}
			return List.of();
		}

		/**
		 * 重置文本流状态，不推送 TextEnded 事件。
		 * <p>
		 * 用于 LLM 流式响应失败且错误可重试的场景：清掉当前不完整文本段的 textId 和累积缓冲， 使重试后 LLM 推送新 chunk 时能重新创建新
		 * textId（避免与失败前的部分内容混在一起）。 不推 TextEnded 是为了让前端 Part 保持"未 finalize"状态，StepRetrying
		 * 事件到达时 clearStreamingParts 能正确清理掉这些不完整内容。
		 * </p>
		 */
		public void reset() {
			textId = null;
			buffer.setLength(0);
		}

	}

	/**
	 * 推理流状态管理。
	 * <p>
	 * 维护当前推理段的 ID 和累积缓冲。
	 * </p>
	 */
	public static class ReasoningStreamState {

		private final SessionId sessionId;

		private final TurnId turnId;

		private final StepId stepId;

		private ReasoningId reasoningId;

		/**
		 * 本推理段对应的 metadata key（首个带内容的推理 chunk 命中）。 基本恒定；跨 chunk 异常切换 key 时以首个非 null 为准。
		 */
		private String reasoningKey;

		private final StringBuilder buffer = new StringBuilder();

		public ReasoningStreamState(SessionId sessionId, TurnId turnId, StepId stepId) {
			this.sessionId = sessionId;
			this.turnId = turnId;
			this.stepId = stepId;
		}

		/**
		 * 追加推理块，返回产生的事件列表。
		 * @param key 本推理块对应的 metadata key（首个带内容的推理 chunk 决定本段 reasoningKey）
		 * @param chunk 推理块
		 * @return 事件列表（首个 chunk 返回 [ReasoningStarted, ReasoningDelta]，后续返回
		 * [ReasoningDelta]）
		 */
		public List<SessionEvent> appendChunk(String key, String chunk) {
			List<SessionEvent> events = new ArrayList<>();
			if (reasoningKey == null && key != null) {
				reasoningKey = key;
			}
			if (reasoningId == null) {
				reasoningId = ReasoningId.create();
				events.add(new ReasoningStarted(sessionId, turnId, stepId, reasoningId, Instant.now()));
			}
			buffer.append(chunk);
			events.add(new ReasoningDelta(sessionId, turnId, stepId, reasoningId, chunk, Instant.now()));
			return events;
		}

		/**
		 * 结束推理段，返回 ReasoningEnded 事件（携带 reasoningKey）。
		 * @return 事件列表（如果有活跃推理段，返回 [ReasoningEnded]，否则返回空列表）
		 */
		public List<SessionEvent> endIfNeeded() {
			if (reasoningId != null) {
				List<SessionEvent> events = new ArrayList<>();
				events.add(new ReasoningEnded(sessionId, turnId, stepId, reasoningId, reasoningKey, buffer.toString(),
						Instant.now()));
				reasoningId = null;
				return events;
			}
			return List.of();
		}

		/**
		 * 重置推理流状态，不推送 ReasoningEnded 事件。
		 * <p>
		 * 语义同 {@link TextStreamState#reset()}：用于可重试错误场景，清掉不完整推理段， 让前端 clearStreamingParts
		 * 能正确清理。
		 * </p>
		 */
		public void reset() {
			reasoningId = null;
			reasoningKey = null;
			buffer.setLength(0);
		}

	}

}