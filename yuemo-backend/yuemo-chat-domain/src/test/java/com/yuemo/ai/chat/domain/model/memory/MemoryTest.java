package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * {@link Memory} 记忆聚合根状态机单元测试。
 * <p>
 * 对齐设计文档 §5.4 生命周期状态机：创建→ACTIVE；(手动归档/评分低于阈值)→ARCHIVED；软删除→DELETED； 从 ARCHIVED/DELETED
 * 恢复→ACTIVE。
 * </p>
 * <p>
 * 纯单元测试，无 IO、无 Spring 容器。
 * </p>
 */
@DisplayName("Memory 聚合根状态机与生命周期")
class MemoryTest {

	private static final MemoryMetadata META = MemoryMetadata.create(Map.of("tag1", "tag1"), "MANUAL", null, null,
			Map.of());

	@Test
	void 创建时默认ACTIVE且重要性取类型默认值() {
		Memory memory = Memory.create("用户偏好中文注释", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, META);
		assertThat(memory.status()).isEqualTo(MemoryStatus.ACTIVE);
		assertThat(memory.importance()).isEqualTo(MemoryType.USER_PREFERENCE.defaultImportance());
		assertThat(memory.accessCount()).isZero();
		assertThat(memory.createdAt()).isNotNull();
		assertThat(memory.lastAccessedAt()).isNotNull();
	}

	@Test
	void recordAccess递增访问次数并刷新访问时间() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		Instant before = memory.lastAccessedAt();
		int beforeCount = memory.accessCount();

		memory.recordAccess();

		assertThat(memory.accessCount()).isEqualTo(beforeCount + 1);
		assertThat(memory.lastAccessedAt()).isAfterOrEqualTo(before);
	}

	@Test
	void updateContent更新内容与更新时间() {
		Memory memory = Memory.create("旧内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		Instant before = memory.updatedAt();

		memory.updateContent("新内容");

		assertThat(memory.content()).isEqualTo("新内容");
		assertThat(memory.updatedAt()).isAfterOrEqualTo(before);
	}

	@Test
	void 状态机active转archived再转deleted() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);

		memory.archive();
		assertThat(memory.status()).isEqualTo(MemoryStatus.ARCHIVED);
		assertThat(memory.isRecallable()).isFalse();

		memory.softDelete();
		assertThat(memory.status()).isEqualTo(MemoryStatus.DELETED);
		assertThat(memory.isRecallable()).isFalse();
	}

	@Test
	void restore从archived恢复为active() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		memory.archive();

		memory.restore();

		assertThat(memory.status()).isEqualTo(MemoryStatus.ACTIVE);
		assertThat(memory.isRecallable()).isTrue();
	}

	@Test
	void restore从deleted恢复为active() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		memory.softDelete();

		memory.restore();

		assertThat(memory.status()).isEqualTo(MemoryStatus.ACTIVE);
	}

	@Test
	void markSuperseded退出召回并携带取代者指针() {
		Memory memory = Memory.create("用户居住在北京", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, META);
		String replacementId = MemoryId.generate().value();

		memory.markSuperseded(replacementId);

		assertThat(memory.status()).isEqualTo(MemoryStatus.SUPERSEDED);
		assertThat(memory.supersededBy()).isEqualTo(replacementId);
		assertThat(memory.isRecallable()).isFalse();
	}

	@Test
	void markMerged退出召回并指向合并产物() {
		Memory memory = Memory.create("碎片记忆", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		String mergedIntoId = MemoryId.generate().value();

		memory.markMerged(mergedIntoId);

		assertThat(memory.status()).isEqualTo(MemoryStatus.MERGED);
		assertThat(memory.supersededBy()).isEqualTo(mergedIntoId);
		assertThat(memory.isRecallable()).isFalse();
	}

	@Test
	void restore从superseded恢复为active并清空指针() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		memory.markSuperseded(MemoryId.generate().value());

		memory.restore();

		assertThat(memory.status()).isEqualTo(MemoryStatus.ACTIVE);
		assertThat(memory.supersededBy()).isNull();
		assertThat(memory.isRecallable()).isTrue();
	}

	@Test
	void recallPriority随时间衰减且重要性越高优先级越高() {
		// 近期高重要性 vs 近期低重要性
		Memory high = Memory.create("核心偏好", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, META);
		Memory low = Memory.create("普通参考", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		assertThat(high.recallPriority()).isGreaterThan(low.recallPriority());

		// 30 天未更新：权重衰减过半（importance / (1 + 30) < importance / 2）
		Instant old = Instant.now().minus(30, ChronoUnit.DAYS);
		Memory stale = Memory.rebuild(MemoryId.generate(), "旧记忆", MemoryType.REFERENCE, MemoryScope.GLOBAL, META, old,
				old, old, 0, MemoryStatus.ACTIVE, 0.9f, null);
		assertThat(stale.recallPriority()).isLessThan(0.9 / 2);
	}

	@Test
	void adjustImportance钳制在0到1区间() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		float original = memory.importance();

		memory.adjustImportance(1.0f);
		assertThat(memory.importance()).isEqualTo(1.0f);

		memory.adjustImportance(-2.0f);
		assertThat(memory.importance()).isZero();

		// 小幅度调整在区间内
		Memory step = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		step.adjustImportance(0.1f);
		assertThat(step.importance()).isEqualTo(original + 0.1f);
	}

	@Test
	void rebuild保留完整字段供持久化重建() {
		MemoryId id = MemoryId.generate();
		Instant createdAt = Instant.parse("2026-08-01T00:00:00Z");
		Instant updatedAt = Instant.parse("2026-08-10T00:00:00Z");
		Instant lastAccessed = Instant.parse("2026-08-15T00:00:00Z");

		Memory memory = Memory.rebuild(id, "重建内容", MemoryType.PROJECT_DECISION, MemoryScope.PROJECT, META, createdAt,
				updatedAt, lastAccessed, 5, MemoryStatus.SUPERSEDED, 0.8f, id.value());

		assertThat(memory.id()).isEqualTo(id);
		assertThat(memory.content()).isEqualTo("重建内容");
		assertThat(memory.type()).isEqualTo(MemoryType.PROJECT_DECISION);
		assertThat(memory.scope()).isEqualTo(MemoryScope.PROJECT);
		assertThat(memory.createdAt()).isEqualTo(createdAt);
		assertThat(memory.updatedAt()).isEqualTo(updatedAt);
		assertThat(memory.lastAccessedAt()).isEqualTo(lastAccessed);
		assertThat(memory.accessCount()).isEqualTo(5);
		assertThat(memory.status()).isEqualTo(MemoryStatus.SUPERSEDED);
		assertThat(memory.importance()).isEqualTo(0.8f);
		assertThat(memory.supersededBy()).isEqualTo(id.value());
	}

	@Test
	void computeRetentionScore委托评分公式() {
		Memory memory = Memory.create("内容", MemoryType.REFERENCE, MemoryScope.GLOBAL, META);
		RetentionScore score = memory.computeRetentionScore();
		assertThat(score.score()).isBetween(0.0f, 1.0f);
	}

	@Test
	void 会话历史类型判定() {
		Memory summary = Memory.create("摘要", MemoryType.SESSION_SUMMARY, MemoryScope.SESSION, META);
		Memory insight = Memory.create("洞察", MemoryType.SESSION_INSIGHT, MemoryScope.SESSION, META);
		Memory preference = Memory.create("偏好", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, META);

		assertThat(summary.isSessionType()).isTrue();
		assertThat(insight.isSessionType()).isTrue();
		assertThat(preference.isSessionType()).isFalse();
	}

}
