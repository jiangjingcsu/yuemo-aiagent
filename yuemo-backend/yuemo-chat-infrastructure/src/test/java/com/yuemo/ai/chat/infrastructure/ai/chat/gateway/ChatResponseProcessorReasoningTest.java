package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import com.yuemo.ai.chat.domain.model.session.event.ReasoningDelta;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningStarted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextDelta;
import com.yuemo.ai.chat.domain.model.session.event.TextStarted;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * ChatResponseProcessor reasoning 提取单元测试。
 * <p>
 * 验证 reasoning 统一从 AssistantMessage.metadata 提取的逻辑（流式/非流式路径一致，由
 * YuemoOpenAiChatModel.chunkToChatCompletion 透传 delta._additionalProperties 到
 * message._additionalProperties 保证）：
 * <ul>
 * <li>驼峰 key {@code reasoningContent}（YuemoOpenAiChatModel 标准）</li>
 * <li>snake_case key {@code reasoning_content} 等兜底（兼容其他 ChatModel 实现）</li>
 * <li>reasoning→text 切换时主动收尾 reasoning 流</li>
 * </ul>
 * </p>
 */
class ChatResponseProcessorReasoningTest {

	private final SessionId sessionId = SessionId.create();

	private final TurnId turnId = TurnId.create();

	private final StepId stepId = StepId.create();

	@Test
	void should_extract_reasoning_from_camelCase_metadata_key() {
		// 模拟 YuemoOpenAiChatModel 的行为：metadata 用驼峰 key reasoningContent
		AssistantMessage output = AssistantMessage.builder()
			.content("")
			.properties(Map.of("reasoningContent", "正在思考..."))
			.build();
		ChatResponse response = new ChatResponse(List.of(new Generation(output)));

		var textState = new ChatResponseProcessor.TextStreamState(sessionId, turnId, stepId);
		var reasoningState = new ChatResponseProcessor.ReasoningStreamState(sessionId, turnId, stepId);

		List<SessionEvent> events = ChatResponseProcessor.handleChatResponse(response, textState, reasoningState);

		// 应产生 ReasoningStarted + ReasoningDelta 两个事件
		assertThat(events).hasSize(2);
		assertThat(events.get(0)).isInstanceOf(ReasoningStarted.class);
		assertThat(events.get(1)).isInstanceOf(ReasoningDelta.class);
		assertThat(((ReasoningDelta) events.get(1)).delta()).isEqualTo("正在思考...");
	}

	@Test
	void should_extract_reasoning_from_snake_case_metadata_key_as_fallback() {
		// 兜底：某些 ChatModel 实现可能用下划线 key
		AssistantMessage output = AssistantMessage.builder()
			.content("")
			.properties(Map.of("reasoning_content", "fallback 思考"))
			.build();
		ChatResponse response = new ChatResponse(List.of(new Generation(output)));

		var textState = new ChatResponseProcessor.TextStreamState(sessionId, turnId, stepId);
		var reasoningState = new ChatResponseProcessor.ReasoningStreamState(sessionId, turnId, stepId);

		List<SessionEvent> events = ChatResponseProcessor.handleChatResponse(response, textState, reasoningState);

		assertThat(events).hasSize(2);
		assertThat(events.get(1)).isInstanceOf(ReasoningDelta.class);
		assertThat(((ReasoningDelta) events.get(1)).delta()).isEqualTo("fallback 思考");
	}

	@Test
	void should_not_produce_reasoning_events_when_metadata_empty() {
		AssistantMessage output = AssistantMessage.builder().content("正常回复").build();
		ChatResponse response = new ChatResponse(List.of(new Generation(output)));

		var textState = new ChatResponseProcessor.TextStreamState(sessionId, turnId, stepId);
		var reasoningState = new ChatResponseProcessor.ReasoningStreamState(sessionId, turnId, stepId);

		List<SessionEvent> events = ChatResponseProcessor.handleChatResponse(response, textState, reasoningState);

		// 无 reasoning，只可能有 Text 事件，不应有 Reasoning 事件
		assertThat(events).noneMatch(e -> e instanceof ReasoningStarted || e instanceof ReasoningDelta);
	}

	@Test
	void should_send_plain_text_to_text_state_when_no_reasoning_metadata() {
		// 普通 text chunk（metadata 无 reasoning）：发送到 textState
		AssistantMessage output = AssistantMessage.builder().content("这是普通文本回复").build();
		ChatResponse response = new ChatResponse(List.of(new Generation(output)));

		var textState = new ChatResponseProcessor.TextStreamState(sessionId, turnId, stepId);
		var reasoningState = new ChatResponseProcessor.ReasoningStreamState(sessionId, turnId, stepId);

		List<SessionEvent> events = ChatResponseProcessor.handleChatResponse(response, textState, reasoningState);

		// 应产生 TextStarted + TextDelta 两个事件，不应有 Reasoning 事件
		assertThat(events).hasSize(2);
		assertThat(events.get(0)).isInstanceOf(TextStarted.class);
		assertThat(events.get(1)).isInstanceOf(TextDelta.class);
		assertThat(((TextDelta) events.get(1)).delta()).isEqualTo("这是普通文本回复");
		// 不应产生 Reasoning 事件
		assertThat(events).noneMatch(e -> e instanceof ReasoningStarted || e instanceof ReasoningDelta);
	}

	@Test
	void should_close_reasoning_stream_when_switching_to_text_chunk() {
		// 模拟主流思考模型流式输出顺序：先连续 reasoning chunks（metadata 携带 reasoningContent），
		// 后 text chunk（content 有值、metadata 无 reasoning）。
		// 切换点（首个 text chunk 到达）应主动收尾 reasoning 流推 ReasoningEnded，使事件顺序为：
		// ReasoningStarted → ReasoningDelta → ReasoningEnded → TextStarted → TextDelta
		var textState = new ChatResponseProcessor.TextStreamState(sessionId, turnId, stepId);
		var reasoningState = new ChatResponseProcessor.ReasoningStreamState(sessionId, turnId, stepId);

		// 第 1 个 chunk：reasoning（text 空，metadata 携带 reasoningContent）
		AssistantMessage r1 = AssistantMessage.builder()
			.content("")
			.properties(Map.of("reasoningContent", "先思考"))
			.build();
		List<SessionEvent> events1 = ChatResponseProcessor
			.handleChatResponse(new ChatResponse(List.of(new Generation(r1))), textState, reasoningState);

		// 第 2 个 chunk：reasoning（累积到同一 reasoningId）
		AssistantMessage r2 = AssistantMessage.builder()
			.content("")
			.properties(Map.of("reasoningContent", "再思考"))
			.build();
		List<SessionEvent> events2 = ChatResponseProcessor
			.handleChatResponse(new ChatResponse(List.of(new Generation(r2))), textState, reasoningState);

		// 第 3 个 chunk：text（切换点 → 应主动收尾 reasoning 流）
		AssistantMessage t1 = AssistantMessage.builder().content("正式回答").build();
		List<SessionEvent> events3 = ChatResponseProcessor
			.handleChatResponse(new ChatResponse(List.of(new Generation(t1))), textState, reasoningState);

		// 第 1 段：ReasoningStarted + ReasoningDelta
		assertThat(events1).hasSize(2);
		assertThat(events1.get(0)).isInstanceOf(ReasoningStarted.class);
		assertThat(events1.get(1)).isInstanceOf(ReasoningDelta.class);
		assertThat(((ReasoningDelta) events1.get(1)).delta()).isEqualTo("先思考");

		// 第 2 段：仅 ReasoningDelta（累积到同一 reasoningId，不重复 ReasoningStarted）
		assertThat(events2).hasSize(1);
		assertThat(events2.get(0)).isInstanceOf(ReasoningDelta.class);
		assertThat(((ReasoningDelta) events2.get(0)).delta()).isEqualTo("再思考");

		// 第 3 段：ReasoningEnded（携带累积完整文本）+ TextStarted + TextDelta
		assertThat(events3).hasSize(3);
		assertThat(events3.get(0)).isInstanceOf(ReasoningEnded.class);
		assertThat(((ReasoningEnded) events3.get(0)).text()).isEqualTo("先思考再思考");
		// ReasoningEnded 携带解析命中的 metadata key（供全链路以同一 key 回传给 LLM）
		assertThat(((ReasoningEnded) events3.get(0)).reasoningKey()).isEqualTo("reasoningContent");
		assertThat(events3.get(1)).isInstanceOf(TextStarted.class);
		assertThat(events3.get(2)).isInstanceOf(TextDelta.class);
		assertThat(((TextDelta) events3.get(2)).delta()).isEqualTo("正式回答");
	}

}
