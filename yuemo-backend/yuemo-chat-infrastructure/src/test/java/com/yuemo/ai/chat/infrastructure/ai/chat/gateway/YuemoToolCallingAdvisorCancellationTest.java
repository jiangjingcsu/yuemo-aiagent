package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallingManager;

import com.yuemo.ai.chat.domain.port.gateway.ChatSettingsProvider;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;

/**
 * Advisor 取消防护测试（缺口 G4）：令牌已点亮时 doAfterStream 剥离 tool calls， 父类判定无工具调用退出 Agent
 * Loop，不再发起下一轮 LLM 调用（对齐截断过滤的「干净退出」模式）。
 */
class YuemoToolCallingAdvisorCancellationTest {

	private YuemoToolCallingAdvisor advisor;

	@BeforeEach
	void setUp() {
		advisor = new YuemoToolCallingAdvisor(mock(ToolCallingManager.class), mock(ChatContextToolAdapter.class),
				mock(ChatContextMessageConverter.class), mock(ChatSettingsProvider.class));
	}

	@Test
	void 已取消时剥离toolCalls() {
		CompletableFuture<Void> cancelled = new CompletableFuture<>();
		cancelled.complete(null);
		ChatClientResponse response = responseWithToolCall(cancelled);

		ChatClientResponse result = advisor.doAfterStream(response, null);

		assertThat(result.chatResponse().hasToolCalls()).isFalse();
	}

	@Test
	void 未取消时保留toolCalls() {
		ChatClientResponse response = responseWithToolCall(new CompletableFuture<>());

		ChatClientResponse result = advisor.doAfterStream(response, null);

		assertThat(result.chatResponse().hasToolCalls()).isTrue();
	}

	private ChatClientResponse responseWithToolCall(CompletableFuture<Void> cancellation) {
		AssistantMessage message = AssistantMessage.builder()
			.content("调用工具")
			.toolCalls(
					List.of(new AssistantMessage.ToolCall("call_1", "function", "bash", "{\"command\":\"sleep 30\"}")))
			.build();
		ChatResponse chatResponse = ChatResponse.builder()
			.generations(
					List.of(new Generation(message, ChatGenerationMetadata.builder().finishReason("stop").build())))
			.build();
		Map<String, Object> context = Map.of(AdvisorConstants.CTX_STREAM_CALLBACKS, mock(StreamCallbacks.class),
				AdvisorConstants.CTX_STREAM_CANCELLATION, cancellation);
		return ChatClientResponse.builder().chatResponse(chatResponse).context(context).build();
	}

}