package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.observation.ToolCallingObservationConvention;
import org.springframework.beans.factory.ObjectProvider;

import com.yuemo.ai.chat.domain.port.gateway.ExtraLogPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;

import io.micrometer.observation.ObservationRegistry;

/**
 * 取消入口短路测试（缺口 G1 编排层）：令牌已点亮时整批工具不执行、不发 ToolStarted （无 ToolStarted 即无 assistant toolCalls
 * 投影，天然无悬空），并抛 CancellationException 终止 Agent Loop 递归（订阅已取消，异常被 Reactor 丢弃，不再发起下一轮 LLM
 * 调用）。
 */
class ParallelToolCallingManagerCancellationTest {

	private StreamCallbacks callbacks;

	private ParallelToolCallingManager manager;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		callbacks = mock(StreamCallbacks.class);
		ObjectProvider<ObservationRegistry> obsProvider = mock(ObjectProvider.class);
		when(obsProvider.getIfUnique(any())).thenReturn(ObservationRegistry.NOOP);
		// 第二参数类型是 ObjectProvider<ToolCallingObservationConvention>（非
		// ObservationRegistry）：
		// 两者是无关联的参数化类型，方法调用处若类型不符会直接编译报错，必须精确声明
		ObjectProvider<ToolCallingObservationConvention> convProvider = mock(ObjectProvider.class);
		manager = new ParallelToolCallingManager(obsProvider, convProvider, mock(ExtraLogPort.class));
	}

	@Test
	void 令牌已点亮时入口短路不执行工具() {
		CompletableFuture<Void> cancelled = new CompletableFuture<>();
		cancelled.complete(null);
		Prompt prompt = newPrompt(cancelled);

		assertThatThrownBy(() -> manager.executeToolCalls(prompt, chatResponseWithToolCall()))
			.isInstanceOf(CancellationException.class);

		verify(callbacks, never()).onToolStart(any());
		verify(callbacks, never()).onStepEnd(any());
	}

	private Prompt newPrompt(CompletableFuture<Void> cancellation) {
		Map<String, Object> toolContext = new HashMap<>();
		toolContext.put(AdvisorConstants.CTX_STREAM_CALLBACKS, callbacks);
		toolContext.put(AdvisorConstants.CTX_STREAM_CANCELLATION, cancellation);
		ToolCallingChatOptions options = OpenAiChatOptions.builder().toolContext(toolContext).build();
		return new Prompt(List.of(), options);
	}

	private ChatResponse chatResponseWithToolCall() {
		AssistantMessage message = AssistantMessage.builder()
			.content("调用工具")
			.toolCalls(
					List.of(new AssistantMessage.ToolCall("call_1", "function", "bash", "{\"command\":\"sleep 30\"}")))
			.build();
		return ChatResponse.builder()
			.generations(
					List.of(new Generation(message, ChatGenerationMetadata.builder().finishReason("stop").build())))
			.build();
	}

}