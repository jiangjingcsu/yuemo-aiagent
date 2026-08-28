package com.yuemo.ai.chat.domain.model.memory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 记忆保留评分值对象 — 综合重要性、时间衰减、访问频率计算。
 * <p>
 * 评分公式：score = importance * 0.4 + recencyFactor * 0.3 + frequencyFactor * 0.3
 * </p>
 * <p>
 * recencyFactor = max(0, 1 - daysSinceLastAccess / 60) frequencyFactor = min(1.0,
 * accessCount / 20)
 * </p>
 *
 * @param score 保留评分（0.0~1.0），越低越容易被淘汰
 */
public record RetentionScore(float score) {

	/** 计算保留评分 */
	public static RetentionScore compute(float importance, Instant lastAccessedAt, int accessCount, Instant now) {
		long days = ChronoUnit.DAYS.between(lastAccessedAt, now);
		float recencyFactor = (float) Math.max(0, 1.0 - days / 60.0);
		float frequencyFactor = (float) Math.min(1.0, accessCount / 20.0f);
		float computed = importance * 0.4f + recencyFactor * 0.3f + frequencyFactor * 0.3f;
		return new RetentionScore(Math.min(1.0f, Math.max(0.0f, computed)));
	}

	/** 是否低于阈值（触发归档/淘汰） */
	public boolean isBelowThreshold(float threshold) {
		return score < threshold;
	}
}
