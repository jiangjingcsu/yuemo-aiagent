package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

/**
 * {@link MemoryRecallService} 访问计数批量刷新的并发安全测试（原 infra 层
 * {@code SpringAiVectorMemoryRecallerTest} 召回侧断言迁移至此）。
 * <p>
 * 召回器重构为 application 层端口用例编排后，访问计数副作用不再直接触碰 VectorStore，而是经
 * {@link MemoryRepository#mutate} 原子读-改-写。核心校验：
 * <ul>
 * <li>软删除后的记忆不会被访问计数刷新「复活」（回归 2026-08-22 删除失效 bug）</li>
 * <li>ACTIVE 记忆访问计数正常刷新</li>
 * </ul>
 * 仓储用最小内存桩（真实内存状态 + mutate 原子读-改-写），不引入 Spring 容器与 infra 具体类。
 * </p>
 */
@DisplayName("MemoryRecallService 访问计数批量刷新")
class MemoryRecallServiceTest {

	/** 最小内存仓储：真实内存状态，mutate 原子读-改-写（变更函数返回 null 视为不写回） */
	private static final class InMemoryRepository implements MemoryRepository {

		private final Map<String, Memory> store = new HashMap<>();

		@Override
		public Memory save(Memory memory) {
			store.put(memory.id().value(), memory);
			return memory;
		}

		@Override
		public Optional<Memory> mutate(MemoryId id, UnaryOperator<Memory> mutator) {
			return Optional.ofNullable(store.get(id.value())).map(mutator).map(m -> {
				store.put(m.id().value(), m);
				return m;
			});
		}

		@Override
		public Optional<Memory> findById(MemoryId id) {
			return Optional.ofNullable(store.get(id.value()));
		}

		@Override
		public List<Memory> search(MemoryQuery query) {
			return List.copyOf(store.values());
		}

		@Override
		public List<ScoredMemory> searchScored(MemoryQuery query) {
			throw new UnsupportedOperationException();
		}

		@Override
		public float maxSimilarity(MemoryQuery query) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<Memory> listAll(MemoryQuery query) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<Memory> listAll() {
			throw new UnsupportedOperationException();
		}

		@Override
		public void delete(MemoryId id) {
			store.remove(id.value());
		}

		@Override
		public long countByStatus(String status) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Map<String, Long> countByAllStatuses() {
			throw new UnsupportedOperationException();
		}

	}

	private InMemoryRepository repository;

	private MemoryRecallService recaller;

	@BeforeEach
	void setUp() {
		repository = new InMemoryRepository();
		recaller = new MemoryRecallService();
		recaller.bind(repository);
	}

	/** 构造并保存一条 ACTIVE 记忆 */
	private Memory saveActiveMemory() {
		Memory memory = Memory.create("用户的名字是张三", MemoryType.USER_PROFILE, MemoryScope.GLOBAL,
				MemoryMetadata.create(Map.of(), "TEST", null, null, Map.of()));
		repository.save(memory);
		return memory;
	}

	@Test
	@DisplayName("软删除后的记忆不会被访问计数批量刷新复活（删除与 flush 并发安全）")
	void flushDoesNotReviveDeletedMemory() {
		Memory memory = saveActiveMemory();

		// 召回命中 → 记入待刷新集合（此时记忆为 ACTIVE）
		recaller.recall(MemoryQuery.forAgent("名字", 3));

		// 软删除（与 pending 刷新之间存在时间差，模拟真实并发场景）
		repository.mutate(memory.id(), latest -> {
			latest.softDelete();
			return latest;
		});

		// 触发批量刷新：旧实现写回召回时的 ACTIVE 旧快照 → 复活；新实现锁内跳过非 ACTIVE
		recaller.shutdown();

		assertThat(repository.findById(memory.id()).orElseThrow().status()).isEqualTo(MemoryStatus.DELETED);
	}

	@Test
	@DisplayName("仍为 ACTIVE 的记忆访问计数正常刷新")
	void flushRefreshesAccessCount() {
		Memory memory = saveActiveMemory();
		int before = memory.accessCount();

		recaller.recall(MemoryQuery.forAgent("名字", 3));
		recaller.shutdown();

		Memory after = repository.findById(memory.id()).orElseThrow();
		assertThat(after.accessCount()).isEqualTo(before + 1);
		assertThat(after.status()).isEqualTo(MemoryStatus.ACTIVE);
	}

}
