package com.yuemo.ai.chat.infrastructure.memory.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.store.AtomicVectorStoreWriter;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStoreRegistry;

/**
 * {@link MemoryRepositoryFactoryImpl} 单元测试 —— 按存储范式选型路由（原 {@code MemoryRepositoryRouter}
 * 路由断言迁移至此）。
 * <p>
 * 两个仓储实现（markdown / vector）不注册为 Spring Bean，本工厂是唯一创建点，按范式返回对应实例。
 * configHolder/storeRegistry/atomicWriter 用 Mockito mock（仅构造占位，不触达具体方法）。
 * </p>
 */
@DisplayName("MemoryRepositoryFactoryImpl 范式路由")
class MemoryRepositoryFactoryImplTest {

	private final MemoryRepositoryFactoryImpl factory = new MemoryRepositoryFactoryImpl(
			mock(BusinessConfigHolder.class), mock(MemoryStoreRegistry.class), mock(AtomicVectorStoreWriter.class));

	@Test
	@DisplayName("document 范式：create() 返回 MarkdownMemoryRepository 实例")
	void document_mode_returns_markdown() {
		assertThat(factory.create(MemoryStorageMode.DOCUMENT)).isInstanceOf(MarkdownMemoryRepository.class);
	}

	@Test
	@DisplayName("vector 范式：create() 返回向量仓储实例")
	void vector_mode_returns_vector() {
		assertThat(factory.create(MemoryStorageMode.VECTOR)).isInstanceOf(SpringAiVectorMemoryRepository.class);
	}

	@Test
	@DisplayName("storageMode 缺失（null）：兜底返回向量仓储（默认范式）")
	void null_mode_fallbacks_to_vector() {
		assertThat(factory.create(null)).isInstanceOf(SpringAiVectorMemoryRepository.class);
	}

	@Test
	@DisplayName("同一范式复用同一实例（保证数据一致）")
	void same_mode_reuses_same_instance() {
		assertThat(factory.create(MemoryStorageMode.DOCUMENT)).isSameAs(factory.create(MemoryStorageMode.DOCUMENT));
		assertThat(factory.create(MemoryStorageMode.VECTOR)).isSameAs(factory.create(MemoryStorageMode.VECTOR));
	}

}
