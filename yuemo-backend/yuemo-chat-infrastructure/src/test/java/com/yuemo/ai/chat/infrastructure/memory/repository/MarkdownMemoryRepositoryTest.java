package com.yuemo.ai.chat.infrastructure.memory.repository;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MarkdownMemoryRepository 单元测试（文档型记忆仓储）。
 * <p>
 * 使用 {@code dirOverride} 构造驱动到临时目录，验证 frontmatter 无损往返、增删查与相似度降级语义。
 * </p>
 */
class MarkdownMemoryRepositoryTest {

	@TempDir
	Path tempDir;

	private MarkdownMemoryRepository newRepo() {
		return new MarkdownMemoryRepository(null, tempDir);
	}

	/** 一条带完整元数据的用户偏好记忆 */
	private Memory sampleMemory() {
		MemoryMetadata meta = MemoryMetadata.create(Map.of("lang", "lang", "region", "region"), "AUTO", "ws-1", null,
				Map.of("foo", "bar", "count", 42));
		return Memory.create("用户偏好中文", MemoryType.USER_PREFERENCE, MemoryScope.PROJECT, meta);
	}

	@Test
	void frontmatterRoundTrip_preservesAllFields() {
		MarkdownMemoryRepository repo = newRepo();
		Memory saved = repo.save(sampleMemory());

		// 文件落盘：tempDir/<id>.md 存在
		assertThat(tempDir.resolve(saved.id().value() + ".md")).exists();

		Memory loaded = repo.findById(saved.id()).orElseThrow();
		assertThat(loaded.content()).isEqualTo("用户偏好中文");
		assertThat(loaded.type()).isEqualTo(MemoryType.USER_PREFERENCE);
		assertThat(loaded.scope()).isEqualTo(MemoryScope.PROJECT);
		assertThat(loaded.status()).isEqualTo(MemoryStatus.ACTIVE);
		assertThat(loaded.importance()).isEqualTo(saved.importance());
		assertThat(loaded.createdAt()).isEqualTo(saved.createdAt());

		// 元数据逐项断言
		assertThat(loaded.metadata().tags()).isEqualTo(Map.of("lang", "lang", "region", "region"));
		assertThat(loaded.metadata().source()).isEqualTo("AUTO");
		assertThat(loaded.metadata().workspaceId()).isEqualTo("ws-1");
		assertThat(loaded.metadata().sessionId()).isNull();
		assertThat(loaded.metadata().extra()).isEqualTo(Map.of("foo", "bar", "count", 42));
	}

	@Test
	void crud_saveFindDelete() {
		MarkdownMemoryRepository repo = newRepo();
		Memory saved = repo.save(sampleMemory());
		assertThat(repo.findById(saved.id())).isPresent();

		repo.delete(saved.id());
		assertThat(repo.findById(saved.id())).isEmpty();
		assertThat(tempDir.resolve(saved.id().value() + ".md")).doesNotExist();
	}

	@Test
	void maxSimilarity_alwaysZero() {
		MarkdownMemoryRepository repo = newRepo();
		MemoryQuery dedup = MemoryQuery.forDedup("随便什么内容", MemoryScope.PROJECT, "ws-1", null, 5);
		assertThat(repo.maxSimilarity(dedup)).isZero();
	}

	@Test
	void searchScored_degradeWithZeroScores() {
		MarkdownMemoryRepository repo = newRepo();
		Memory saved = repo.save(sampleMemory());

		MemoryQuery query = MemoryQuery.forKeywordSearch("中文", "ws-1", List.of(), null, 10);
		List<ScoredMemory> scored = repo.searchScored(query);

		assertThat(scored).isNotEmpty();
		ScoredMemory sm = scored.get(0);
		assertThat(sm.memory().id()).isEqualTo(saved.id());
		// 文档型降级：相似度 / 综合分 / 命中位置全填 0
		assertThat(sm.vectorSimilarity()).isZero();
		assertThat(sm.combinedScore()).isZero();
		assertThat(sm.keywordHits()).isZero();
	}

	@Test
	void search_degradeToKeywordMatch_filterUnmatched() {
		MarkdownMemoryRepository repo = newRepo();
		repo.save(sampleMemory());
		repo.save(Memory.create("另一个不相关内容", MemoryType.USER_PREFERENCE, MemoryScope.PROJECT,
				MemoryMetadata.create(Map.of(), "AUTO", "ws-1", null, Map.of())));

		// 关键词命中命中其中一条
		List<Memory> hit = repo.search(MemoryQuery.forKeywordSearch("中文", "ws-1", List.of(), null, 10));
		assertThat(hit).hasSize(1);
		assertThat(hit.get(0).content()).isEqualTo("用户偏好中文");

		// workspace 过滤：其它工作区不可见
		List<Memory> otherWs = repo.search(MemoryQuery.forKeywordSearch("中文", "ws-999", List.of(), null, 10));
		assertThat(otherWs).isEmpty();
	}

}