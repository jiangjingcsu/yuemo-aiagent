package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;

/**
 * {@link LengthThresholdTtsTriggerPolicy} 单元测试 —— 验证长度阈值兜底与软边界回退。
 */
class LengthThresholdTtsTriggerPolicyTest {

	@Test
	void 未达阈值不触发() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		assertThat(policy.shouldTrigger("123456789", 0)).isEmpty();
	}

	@Test
	void 达阈值且无软边界时硬切() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		String buffer = "abcdefghijklmnopqrstuvwxyz";
		Optional<TtsSegment> seg = policy.shouldTrigger(buffer, 0);
		assertThat(seg).isPresent();
		// 阈值一半范围内无软边界：在阈值处硬切
		assertThat(seg.get().text()).isEqualTo("abcdefghij");
		assertThat(seg.get().newConsumedOffset()).isEqualTo(10);
	}

	@Test
	void 软边界回退_优先切在逗号后() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		// 阈值位置（10）附近有中文逗号（位置 8）：回退切在其后，不把"ijkl"词组拦腰切
		String buffer = "abcdefgh，ijklmnopqrstuvwxyz";
		Optional<TtsSegment> seg = policy.shouldTrigger(buffer, 0);
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("abcdefgh，");
		assertThat(seg.get().newConsumedOffset()).isEqualTo(9);
	}

	@Test
	void 软边界超出回退下限时硬切() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		// 逗号在位置 3（< 下限 5）：超出回退范围，硬切在阈值处
		String buffer = "abc，defghijklmnopqrstuvwxyz";
		Optional<TtsSegment> seg = policy.shouldTrigger(buffer, 0);
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("abc，defghi");
		assertThat(seg.get().newConsumedOffset()).isEqualTo(10);
	}

	@Test
	void 空格也是软边界() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(8);
		// 英文长句无标点：空格处回退切分，不切在单词中间
		String buffer = "abcdef ghijkl mnopqrstuvwxyz";
		Optional<TtsSegment> seg = policy.shouldTrigger(buffer, 0);
		assertThat(seg).isPresent();
		assertThat(seg.get().text()).isEqualTo("abcdef ");
		assertThat(seg.get().newConsumedOffset()).isEqualTo(7);
	}

	@Test
	void 尾部强制触发全量切出() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		assertThat(policy.forceTrigger("12345", 0)).isPresent();
		assertThat(policy.forceTrigger("1234567890123456789", 5)).isPresent();
		assertThat(policy.forceTrigger("   ", 0)).isEmpty();
	}

	@Test
	void consumedOffset越界返回空() {
		LengthThresholdTtsTriggerPolicy policy = new LengthThresholdTtsTriggerPolicy(10);
		assertThat(policy.shouldTrigger("abc", 10)).isEmpty();
		assertThat(policy.shouldTrigger("abc", -1)).isEmpty();
	}

}
