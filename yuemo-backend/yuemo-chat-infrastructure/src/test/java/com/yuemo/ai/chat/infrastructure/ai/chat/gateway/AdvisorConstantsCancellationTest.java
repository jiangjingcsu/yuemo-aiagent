package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

/**
 * 取消令牌读取辅助方法的 null 安全契约测试。
 * <p>
 * 未注入令牌的 context（如旧单测构造的 Map）必须降级为「永不完成」语义（isDone 恒 false）， 而不是 NPE --
 * 取消令牌是增量能力，兼容所有未注入场景。
 * </p>
 */
class AdvisorConstantsCancellationTest {

	@Test
	void 未注入令牌时返回永不完成语义() {
		Map<String, Object> context = Map.of();

		CompletableFuture<Void> token = AdvisorConstants.streamCancellation(context);

		assertThat(token).isNotNull();
		assertThat(token.isDone()).isFalse();
	}

	@Test
	void 注入令牌时原样返回() {
		CompletableFuture<Void> token = new CompletableFuture<>();
		Map<String, Object> context = Map.of(AdvisorConstants.CTX_STREAM_CANCELLATION, token);

		assertThat(AdvisorConstants.streamCancellation(context)).isSameAs(token);
	}

}