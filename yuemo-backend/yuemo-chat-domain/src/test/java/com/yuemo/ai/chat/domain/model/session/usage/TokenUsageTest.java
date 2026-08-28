package com.yuemo.ai.chat.domain.model.session.usage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TokenUsage#estimate} 字段存在性回退单测。
 * <p>
 * 覆盖 OpenAI / DeepSeek 双协议 usage 提取口径：推理 token 优先采用 provider 显式上报值（
 * {@code completion_tokens_details.reasoning_tokens}），缺失时回退 total 差值估算；缓存写缺失回退 0。 不启动
 * Spring 容器，纯领域模型测试。
 * </p>
 */
@DisplayName("TokenUsage.estimate 字段存在性回退")
class TokenUsageTest {

	@Nested
	@DisplayName("推理 token 回退")
	class ReasoningFallbackTest {

		@Test
		@DisplayName("显式推理优先（DeepSeek：total 已含推理，差值估算恒 0，必须依赖显式字段）")
		void shouldPreferExplicitReasoning() {
			TokenUsage usage = TokenUsage.estimate(865L, 211L, 1076L, 0L, 865L, 205L);

			assertThat(usage.reasoning()).isEqualTo(205L);
		}

		@Test
		@DisplayName("显式推理缺失且 total == input + output → 推理 0")
		void shouldBeZeroWhenTotalEqualsSum() {
			TokenUsage usage = TokenUsage.estimate(100L, 50L, 150L, 0L, null, null);

			assertThat(usage.reasoning()).isZero();
		}

		@Test
		@DisplayName("显式推理缺失但 total 大于 input + output（total 不含推理的兼容 provider）→ 差值估算")
		void shouldFallbackToDifferenceEstimate() {
			TokenUsage usage = TokenUsage.estimate(100L, 50L, 170L, 0L, null, null);

			assertThat(usage.reasoning()).isEqualTo(20L);
		}

	}

	@Nested
	@DisplayName("缓存字段回退")
	class CacheFallbackTest {

		@Test
		@DisplayName("缓存写缺失（OpenAI 标准响应无 cache write 字段）→ 0")
		void shouldDefaultCacheWriteToZeroWhenAbsent() {
			TokenUsage usage = TokenUsage.estimate(100L, 50L, 150L, 10L, null, null);

			assertThat(usage.cache().read()).isEqualTo(10L);
			assertThat(usage.cache().write()).isZero();
		}

		@Test
		@DisplayName("DeepSeek 扩展字段 prompt_cache_miss_tokens 透传为缓存写")
		void shouldCarryDeepSeekCacheWrite() {
			TokenUsage usage = TokenUsage.estimate(865L, 211L, 1076L, 0L, 865L, 205L);

			assertThat(usage.cache().read()).isZero();
			assertThat(usage.cache().write()).isEqualTo(865L);
		}

	}

	@Nested
	@DisplayName("空值兜底")
	class NullGuardTest {

		@Test
		@DisplayName("input 与 output 均为 null → 返回 null")
		void shouldReturnNullWhenNoTokens() {
			assertThat(TokenUsage.estimate(null, null, null, null, null, null)).isNull();
		}

	}

}
