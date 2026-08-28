package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link RetentionScore} 保留评分公式单元测试。
 * <p>
 * 对齐设计文档 §7.3 任务 1 的评分公式： score = importance * 0.4 + recencyFactor * 0.3 +
 * frequencyFactor * 0.3 recencyFactor = max(0, 1 - 距上次访问天数 / 60) frequencyFactor = min(1,
 * accessCount / 20)
 * </p>
 * <p>
 * 纯函数测试，无 IO、无 Spring 容器。
 * </p>
 */
@DisplayName("RetentionScore 保留评分公式")
class RetentionScoreTest {

	private static final Instant NOW = Instant.parse("2026-08-21T00:00:00Z");

	/** 构造 N 天前的时刻 */
	private static Instant daysAgo(int days) {
		return NOW.minus(days, ChronoUnit.DAYS);
	}

	@Test
	void 高重要高频访问最新访问评分接近上限() {
		// importance=1.0 → 0.4；recency=1（今天访问）→ 0.3；frequency=1（accessCount>=20）→ 0.3
		RetentionScore score = RetentionScore.compute(1.0f, NOW, 20, NOW);
		assertThat(score.score()).isEqualTo(1.0f);
	}

	@Test
	void 低重要久未访问零访问评分低于归档阈值() {
		// importance=0.4 → 0.16；recency=0（>60天前）→ 0；frequency=0 → 0
		RetentionScore score = RetentionScore.compute(0.4f, daysAgo(70), 0, NOW);
		assertThat(score.score()).isLessThan(0.2f);
	}

	@Test
	void 仅时间衰减中间值计算正确() {
		// importance=0.5 → 0.2；访问在 30 天前 → recency=0.5 → 0.15；frequency=0 → 0
		RetentionScore score = RetentionScore.compute(0.5f, daysAgo(30), 0, NOW);
		// 浮点运算有微小误差，用容差断言
		assertThat(score.score()).isCloseTo(0.35f, offset(0.0001f));
	}

	@Test
	void 访问频率封顶于1() {
		// frequencyFactor = min(1, accessCount/20)，accessCount=20 即封顶，
		// accessCount=100 与 accessCount=20 结果相同（importance=0.5 时总分上限 0.8）
		RetentionScore capped = RetentionScore.compute(0.5f, NOW, 100, NOW);
		RetentionScore atBoundary = RetentionScore.compute(0.5f, NOW, 20, NOW);
		assertThat(capped.score()).isEqualTo(atBoundary.score());
		assertThat(capped.score()).isEqualTo(0.8f);
	}

	@Test
	void 时间衰减下限为0() {
		// 超过 60 天未访问，recencyFactor 钳制为 0，不出现负分
		RetentionScore score = RetentionScore.compute(0.5f, daysAgo(365), 0, NOW);
		assertThat(score.score()).isEqualTo(0.2f);
	}

	@Test
	void 分数始终在0到1区间() {
		RetentionScore low = RetentionScore.compute(0.0f, daysAgo(365), 0, NOW);
		RetentionScore high = RetentionScore.compute(1.0f, NOW, 999, NOW);
		assertThat(low.score()).isBetween(0.0f, 1.0f);
		assertThat(high.score()).isBetween(0.0f, 1.0f);
	}

	@Test
	void 低于阈值判定() {
		RetentionScore low = new RetentionScore(0.15f);
		RetentionScore high = new RetentionScore(0.5f);
		assertThat(low.isBelowThreshold(0.2f)).isTrue();
		assertThat(high.isBelowThreshold(0.2f)).isFalse();
	}

	@Test
	void 恰好等于阈值不归档() {
		// 规则：score < threshold 才归档，等于阈值不归档
		RetentionScore score = new RetentionScore(0.2f);
		assertThat(score.isBelowThreshold(0.2f)).isFalse();
	}

}
