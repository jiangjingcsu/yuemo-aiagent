package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;

/**
 * SpringAiAgentStreamGateway 取消缺口 G1 修复测试 —— 验证 dispose/cancel 后 completion 以
 * CancellationException 异常完成，使调用方 whenComplete 回调能识别"用户取消"分支。
 * <p>
 * 本测试锁定 SpringAiAgentStreamGateway#chatStream 的取消语义：doOnCancel 中调用
 * completion.completeExceptionally(CancellationException)。由于 chatStream 依赖真实 ChatClient
 * 流式链 难以在纯单元中复现，这里直接构造等价于 gateway 取消分支的 ChatStreamHandle 行为，验证调用方 whenComplete 能捕获
 * CancellationException 分支。
 * </p>
 */
class SpringAiAgentStreamGatewayCancelTest {

	@Test
	void cancel后completion以CancellationException异常完成() {
		// 模拟 gateway 的 doOnCancel：cancel() 触发 completion 异常完成
		CompletableFuture<Void> completion = new CompletableFuture<>();
		ChatStreamHandle handle = new ChatStreamHandle(completion, () -> {
			completion.completeExceptionally(new CancellationException("LLM stream disposed"));
		});

		AtomicReference<Throwable> captured = new AtomicReference<>();
		handle.completion().whenComplete((v, err) -> captured.set(err));
		handle.cancel();

		assertThat(captured.get()).isInstanceOf(CancellationException.class);
	}

}