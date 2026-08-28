package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.application.service.MemoryImportExportService.ImportExportResult;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.ScoredMemory;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

/**
 * {@link MemoryImportExportService} 单元测试 —— 记忆 markdown 导入/导出编排语义验证。
 * <p>
 * 核心断言：
 * <ul>
 * <li>向量模式导出：把向量仓储全量写入 markdown（exported=向量条数）</li>
 * <li>文档型范式（document）下导入/导出均抛 {@link BusinessException}（约定业务错误）</li>
 * <li>向量模式导入：从 markdown 读取并写入向量仓储（imported=markdown 可解析条数）</li>
 * </ul>
 * 两侧仓储均用内存桩（向量侧 {@link FakeVectorRepository} 固定种子、markdown 侧
 * {@link FakeMarkdownRepository} 可写可读），不依赖 infra 具体类 —— 应用层编排语义自包含。
 * </p>
 */
@DisplayName("MemoryImportExportService 记忆导入导出编排")
class MemoryImportExportServiceTest {

	/** 向量仓储最小桩：构造注入种子，save 记录到保存列表，listAll 返回种子 */
	private static final class FakeVectorRepository implements MemoryRepository {

		private final List<Memory> seeds;

		private final List<Memory> saved = new ArrayList<>();

		FakeVectorRepository(Memory... seeds) {
			this.seeds = Arrays.asList(seeds);
		}

		List<Memory> saved() {
			return saved;
		}

		@Override
		public Memory save(Memory memory) {
			saved.add(memory);
			return memory;
		}

		@Override
		public List<Memory> listAll() {
			return seeds;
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
		public List<Memory> search(MemoryQuery query) {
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

	/** markdown 侧仓储最小桩：save 追加、listAll 返回全部已存 —— 观测导入/导出的另一侧存储 */
	private static final class FakeMarkdownRepository implements MemoryRepository {

		private final List<Memory> store = new ArrayList<>();

		@Override
		public Memory save(Memory memory) {
			store.add(memory);
			return memory;
		}

		@Override
		public List<Memory> listAll() {
			return List.copyOf(store);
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
		public List<Memory> search(MemoryQuery query) {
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

	private FakeMarkdownRepository markdownRepository;

	@BeforeEach
	void setUp() {
		markdownRepository = new FakeMarkdownRepository();
	}

	/** 构造用于导入/导出的记忆（真实枚举值：USER_PREFERENCE / GLOBAL） */
	private static Memory memory(String content) {
		MemoryMetadata metadata = MemoryMetadata.create(Map.of("k", "v"), "MANUAL", null, null, Map.of());
		return Memory.create(content, MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL, metadata);
	}

	@Test
	@DisplayName("向量模式导出：全量写入 markdown，exported=向量条数")
	void exportToMarkdown_writesAllToMarkdown() {
		FakeVectorRepository vectorRepository = new FakeVectorRepository(memory("偏好一"), memory("偏好二"));
		MemoryImportExportService service = new MemoryImportExportService(() -> vectorRepository,
				() -> markdownRepository, () -> MemoryStorageMode.VECTOR);

		ImportExportResult result = service.exportToMarkdown();

		assertThat(result).isEqualTo(new ImportExportResult(0, 2, 0));
		assertThat(markdownRepository.listAll()).hasSize(2);
	}

	@Test
	@DisplayName("文档型范式下导出抛业务异常")
	void exportToMarkdown_inDocumentMode_throws() {
		FakeVectorRepository vectorRepository = new FakeVectorRepository();
		MemoryImportExportService service = new MemoryImportExportService(() -> vectorRepository,
				() -> markdownRepository, () -> MemoryStorageMode.DOCUMENT);

		assertThatThrownBy(service::exportToMarkdown).isInstanceOf(BusinessException.class).hasMessageContaining("文档型");
	}

	@Test
	@DisplayName("文档型范式下导入抛业务异常")
	void importFromMarkdown_inDocumentMode_throws() {
		FakeVectorRepository vectorRepository = new FakeVectorRepository();
		MemoryImportExportService service = new MemoryImportExportService(() -> vectorRepository,
				() -> markdownRepository, () -> MemoryStorageMode.DOCUMENT);

		assertThatThrownBy(service::importFromMarkdown).isInstanceOf(BusinessException.class)
			.hasMessageContaining("文档型");
	}

	@Test
	@DisplayName("向量模式导入：从 markdown 读取并写入向量，imported=markdown 条数")
	void importFromMarkdown_readsFromMarkdownAndWritesVector() {
		markdownRepository.save(memory("偏好一"));
		markdownRepository.save(memory("偏好二"));
		FakeVectorRepository vectorRepository = new FakeVectorRepository();
		MemoryImportExportService service = new MemoryImportExportService(() -> vectorRepository,
				() -> markdownRepository, () -> MemoryStorageMode.VECTOR);

		ImportExportResult result = service.importFromMarkdown();

		assertThat(result.imported()).isEqualTo(2);
		assertThat(vectorRepository.saved()).hasSize(2);
	}

}