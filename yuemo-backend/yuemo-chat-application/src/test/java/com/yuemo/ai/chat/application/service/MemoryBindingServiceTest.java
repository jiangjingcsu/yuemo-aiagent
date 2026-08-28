package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepositoryFactory;

/**
 * {@link MemoryBindingService} 单元测试 —— 回调绑定语义验证。
 * <p>
 * 核心断言（对齐分层重构计划「binder 单测」验收项）：
 * <ul>
 * <li>按当前生效 storageMode 绑对实现（DOCUMENT → 文档型、VECTOR → 向量化）</li>
 * <li>配置缺失（memory 段为 null）回退 VECTOR 绑定</li>
 * <li>配置变更后 rebind 成功切换到新仓储，召回器同步跟随</li>
 * <li>rebind 失败（工厂选型异常）保留旧绑定、不破坏现有读写</li>
 * </ul>
 * 工厂与配置端口均用内存桩，不引入 Spring 容器与 infra 具体类 —— 应用层绑定编排语义自包含。
 * </p>
 */
@DisplayName("MemoryBindingService 回调绑定")
class MemoryBindingServiceTest {

	/** 记录被绑定仓储（区分文档型/向量化）与 search 调用，用于观测「绑对实现」与召回器跟随 */
	private static final class RecordingRepository implements MemoryRepository {

		private final String name;

		private int searchCalls;

		RecordingRepository(String name) {
			this.name = name;
		}

		@Override
		public Memory save(Memory memory) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<Memory> search(MemoryQuery query) {
			searchCalls++;
			return List.of();
		}

		@Override
		public Optional<Memory> mutate(MemoryId id, UnaryOperator<Memory> mutator) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Optional<Memory> findById(MemoryId id) {
			throw new UnsupportedOperationException();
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
			throw new UnsupportedOperationException();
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

	/** 配置端口桩：可切换当前生效的 memory 段（模拟配置 PATCH 前后不同快照） */
	private static final class FakeBusinessConfigPort implements BusinessConfigPort {

		private ChatSettings.MemorySection memory;

		@Override
		public BusinessConfigSnapshot current() {
			return new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of());
		}

		@Override
		public BusinessConfigSnapshot patchAndSave(Map<String, Object> patches) {
			throw new UnsupportedOperationException();
		}

		@Override
		public BusinessConfigSnapshot patchSegment(com.yuemo.ai.chat.domain.model.configuration.ConfigSegment segment,
				Map<String, Object> patches) {
			throw new UnsupportedOperationException();
		}

	}

	/** 仓储工厂桩：按范式返回固定实例，记录最近一次选型；可配置对某范式抛异常以模拟选型失败 */
	private static final class FakeMemoryRepositoryFactory implements MemoryRepositoryFactory {

		private final RecordingRepository markdownRepository = new RecordingRepository("markdown");

		private final RecordingRepository vectorRepository = new RecordingRepository("vector");

		private MemoryStorageMode failOnMode;

		@Override
		public MemoryRepository create(MemoryStorageMode mode) {
			if (mode == failOnMode) {
				throw new IllegalStateException("选型失败: " + mode);
			}
			return mode == MemoryStorageMode.DOCUMENT ? markdownRepository : vectorRepository;
		}

	}

	private FakeBusinessConfigPort configPort;

	private FakeMemoryRepositoryFactory factory;

	private MemoryRecallService recaller;

	private MemoryBindingService binder;

	@BeforeEach
	void setUp() {
		configPort = new FakeBusinessConfigPort();
		factory = new FakeMemoryRepositoryFactory();
		recaller = new MemoryRecallService();
		binder = new MemoryBindingService(factory, configPort, recaller);
	}

	@AfterEach
	void tearDown() {
		// 关闭召回器定时/虚拟线程（测试不触发 flush，仅做资源清理）
		recaller.shutdown();
	}

	/** 仅携带 storageMode 的 memory 段（其余字段留空，绑定只读 storageMode） */
	private static ChatSettings.MemorySection memorySection(MemoryStorageMode mode) {
		return new ChatSettings.MemorySection(null, null, null, mode, null, null, null, null, null, null, null);
	}

	@Test
	@DisplayName("按 storageMode=DOCUMENT 绑对文档型仓储")
	void initialize_bindsDocumentRepository() {
		configPort.memory = memorySection(MemoryStorageMode.DOCUMENT);

		binder.initialize();

		assertThat(binder.repository()).isSameAs(factory.markdownRepository);
		// 召回器已跟随绑定：recall 委托到文档型仓储
		recaller.recall(MemoryQuery.forAgent("查询", 3));
		assertThat(factory.markdownRepository.searchCalls).isEqualTo(1);
		assertThat(factory.vectorRepository.searchCalls).isZero();
	}

	@Test
	@DisplayName("按 storageMode=VECTOR 绑对向量化仓储")
	void initialize_bindsVectorRepository() {
		configPort.memory = memorySection(MemoryStorageMode.VECTOR);

		binder.initialize();

		assertThat(binder.repository()).isSameAs(factory.vectorRepository);
		recaller.recall(MemoryQuery.forAgent("查询", 3));
		assertThat(factory.vectorRepository.searchCalls).isEqualTo(1);
		assertThat(factory.markdownRepository.searchCalls).isZero();
	}

	@Test
	@DisplayName("memory 段缺失时回退 VECTOR 绑定")
	void initialize_fallsBackToVectorWhenMemoryAbsent() {
		configPort.memory = null;

		binder.initialize();

		assertThat(binder.repository()).isSameAs(factory.vectorRepository);
	}

	@Test
	@DisplayName("配置变更后 rebind 成功切换到新仓储并跟随召回器")
	void rebind_switchesBindingOnConfigChange() {
		configPort.memory = memorySection(MemoryStorageMode.VECTOR);
		binder.initialize();
		assertThat(binder.repository()).isSameAs(factory.vectorRepository);

		// 配置 PATCH：storageMode 切换为 document
		configPort.memory = memorySection(MemoryStorageMode.DOCUMENT);

		boolean rebound = binder.rebind();

		assertThat(rebound).isTrue();
		assertThat(binder.repository()).isSameAs(factory.markdownRepository);
		recaller.recall(MemoryQuery.forAgent("查询", 3));
		assertThat(factory.markdownRepository.searchCalls).isEqualTo(1);
		assertThat(factory.vectorRepository.searchCalls).isZero();
	}

	@Test
	@DisplayName("rebind 失败（工厂选型异常）保留旧绑定、召回器不漂移")
	void rebind_keepsOldBindingOnFailure() {
		configPort.memory = memorySection(MemoryStorageMode.VECTOR);
		binder.initialize();
		assertThat(binder.repository()).isSameAs(factory.vectorRepository);

		// 配置 PATCH 切 document，但工厂对该范式选型失败
		configPort.memory = memorySection(MemoryStorageMode.DOCUMENT);
		factory.failOnMode = MemoryStorageMode.DOCUMENT;

		boolean rebound = binder.rebind();

		assertThat(rebound).isFalse();
		// 旧绑定保留：仓储引用不变，召回仍走向量化仓储
		assertThat(binder.repository()).isSameAs(factory.vectorRepository);
		recaller.recall(MemoryQuery.forAgent("查询", 3));
		assertThat(factory.vectorRepository.searchCalls).isEqualTo(1);
		assertThat(factory.markdownRepository.searchCalls).isZero();
	}

}
