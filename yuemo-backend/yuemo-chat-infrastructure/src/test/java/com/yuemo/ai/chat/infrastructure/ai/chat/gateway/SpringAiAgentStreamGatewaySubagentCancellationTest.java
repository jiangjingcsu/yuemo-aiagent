package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatClientRegistry;

/**
 * 子代理取消令牌传播测试（Task 7）：双参 chatStream 的「父已取消启动短路」。
 * <p>
 * 父会话取消令牌已点亮时，子代理流不应启动（短路在 try 之前，不触达 ChatClient）， 返回的句柄 completion 以
 * CancellationException 异常完成——YuemoSubagentExecutor 的 {@code completion().get()} 随即抛出，走
 * failTurn 路径。传播挂接（whenComplete）无法在 纯单元中驱动真实流生命周期，由该短路 + 验收清单覆盖。
 * </p>
 */
class SpringAiAgentStreamGatewaySubagentCancellationTest {

	@Test
	void 父令牌已取消时双参chatStream立即短路() {
		// 依赖全部 mock：短路发生在前置检查，不触达 ChatClientRegistry/ChatClient
		SpringAiAgentStreamGateway gateway = new SpringAiAgentStreamGateway(mock(ChatClientRegistry.class),
				mock(ChatContextToolAdapter.class), mock(YuemoToolCallingAdvisor.class),
				mock(LlmRetryStreamAdvisor.class), mock(SessionEventStreamAdvisor.class));
		CompletableFuture<Void> parentCancelled = new CompletableFuture<>();
		parentCancelled.complete(null);

		ChatStreamHandle handle = gateway.chatStream(mock(StreamCallbacks.class), parentCancelled);

		assertThat(handle.completion()).isCompletedExceptionally();
		assertThatThrownBy(() -> handle.completion().join()).isInstanceOf(CancellationException.class);
	}

}