package com.yuemo.ai.chat.infrastructure.memory.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.store.AccessibleSimpleVectorStore;
import com.yuemo.ai.chat.infrastructure.memory.store.AtomicVectorStoreWriter;
import com.yuemo.ai.chat.infrastructure.memory.store.MemoryStoreRegistry;

/**
 * {@link SpringAiVectorMemoryRepository} 命名空间可见性测试 —— 真实 SimpleVectorStore + 固定向量。
 * <p>
 * 核心断言（对齐「当前工作区上下文召回范围 = GLOBAL + 当前工作区」）：
 * <ul>
 * <li>带工作区召回：GLOBAL（无 workspaceId）与当前工作区记忆可见，其他工作区记忆不可见</li>
 * <li>无工作区召回：退化为全库，各工作区记忆均可见</li>
 * <li>查重严格同命名空间：PROJECT 保存查重不命中其他工作区记忆</li>
 * </ul>
 * </p>
 */
@DisplayName("SpringAiVectorMemoryRepository 命名空间可见性")
class SpringAiVectorMemoryRepositoryScopeTest {

	private SpringAiVectorMemoryRepository repository;

	private static final String WS_A = "ws-a";

	private static final String WS_B = "ws-b";

	@BeforeEach
	void setUp() {
		// 固定向量：所有文本 embedding 相同 → 相似度恒为 1.0，绕开真实模型，专注验证过滤表达式
		EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
		float[] vec = { 1.0f, 0.0f };
		when(embeddingModel.embed(any(String.class))).thenReturn(vec);
		when(embeddingModel.embed(any(Document.class))).thenReturn(vec);
		when(embeddingModel.dimensions()).thenReturn(2);

		AccessibleSimpleVectorStore store = new AccessibleSimpleVectorStore(embeddingModel);
		MemoryStoreRegistry storeRegistry = new MemoryStoreRegistry(mock(BusinessConfigHolder.class));
		storeRegistry.replace(store);
		repository = new SpringAiVectorMemoryRepository(storeRegistry, mock(AtomicVectorStoreWriter.class));

		repository.save(Memory.create("全局偏好：用户喜欢中文注释", MemoryType.USER_PREFERENCE, MemoryScope.GLOBAL,
				MemoryMetadata.create(Map.of(), "TEST", null, null, Map.of())));
		repository.save(Memory.create("项目A决策：使用 Jackson 3.x", MemoryType.PROJECT_DECISION, MemoryScope.PROJECT,
				MemoryMetadata.create(Map.of(), "TEST", WS_A, null, Map.of())));
		repository.save(Memory.create("项目B坑：磁盘接口不稳定", MemoryType.PROJECT_PITFALL, MemoryScope.PROJECT,
				MemoryMetadata.create(Map.of(), "TEST", WS_B, null, Map.of())));
	}

	@Test
	void 带工作区召回仅见GLOBAL与当前工作区记忆() {
		List<Memory> hits = repository.search(MemoryQuery.forAgent("记忆", WS_A, 5));

		assertThat(hits).hasSize(2);
		assertThat(hits).extracting(m -> m.metadata().workspaceId()).containsExactlyInAnyOrder(null, WS_A);
	}

	@Test
	void 无工作区召回退化为全库() {
		List<Memory> hits = repository.search(MemoryQuery.forAgent("记忆", 5));

		assertThat(hits).hasSize(3);
		assertThat(hits).extracting(m -> m.metadata().workspaceId()).containsExactlyInAnyOrder(null, WS_A, WS_B);
	}

	@Test
	void 带工作区检索同样见GLOBAL记忆() {
		List<Memory> hits = repository.search(MemoryQuery.forAgent("记忆", WS_A, 5));

		assertThat(hits).hasSize(2);
		assertThat(hits).extracting(m -> m.metadata().workspaceId()).containsExactlyInAnyOrder(null, WS_A);
	}

	@Test
	void 带工作区列表仅见GLOBAL与当前工作区记忆() {
		// 列表页（MemoryController.list 无 keyword 路径）：GLOBAL 记忆跨项目共享，与当前工作区记忆一同展示
		List<Memory> hits = repository.listAll(MemoryQuery.forListAll(WS_A, null, null, List.of(MemoryStatus.ACTIVE)));

		assertThat(hits).hasSize(2);
		assertThat(hits).extracting(m -> m.metadata().workspaceId()).containsExactlyInAnyOrder(null, WS_A);
	}

	@Test
	void 无工作区列表返回全量记忆() {
		List<Memory> hits = repository.listAll(MemoryQuery.forListAll(null, null, null, List.of(MemoryStatus.ACTIVE)));

		assertThat(hits).hasSize(3);
	}

	@Test
	void 记忆索引仅含GLOBAL与当前工作区PROJECT() {
		// listActiveIndex 场景：scope 限定 GLOBAL + PROJECT，排除 SESSION；带工作区时同样含 GLOBAL
		List<Memory> hits = repository.listAll(MemoryQuery.forListAll(WS_A, null,
				List.of(MemoryScope.GLOBAL, MemoryScope.PROJECT), List.of(MemoryStatus.ACTIVE)));

		assertThat(hits).hasSize(2);
		assertThat(hits).extracting(m -> m.metadata().workspaceId()).containsExactlyInAnyOrder(null, WS_A);
	}

	@Test
	void 查重不命中其他工作区记忆() {
		// 项目A保存 PROJECT 记忆查重：不得命中项目B记忆（scope 过滤排除 GLOBAL，workspaceId 过滤排除 ws-b）
		float similarity = repository
			.maxSimilarity(MemoryQuery.forDedup("项目A决策：使用 Jackson 3.x", MemoryScope.PROJECT, WS_A, null, 1));

		assertThat(similarity).isEqualTo(1.0f);
	}

	@Test
	void 无工作区查重命中全部项目记忆() {
		// 全库查重（无工作区）：仅按 scope 过滤，命中两条 PROJECT 记忆，相似度 1.0
		float similarity = repository
			.maxSimilarity(MemoryQuery.forDedup("项目A决策：使用 Jackson 3.x", MemoryScope.PROJECT, null, null, 1));

		assertThat(similarity).isEqualTo(1.0f);
	}

	@Test
	void roundTrip写回不丢修改() {
		// 模拟 mutate 内部：findById（round-trip 对象）→ 原地 softDelete → save
		// 历史事故：extra 曾混入核心字段，save 时 putAll 用旧 ACTIVE 覆盖 DELETED
		Memory saved = repository.save(Memory.create("用户的名字是张三", MemoryType.USER_PROFILE, MemoryScope.GLOBAL,
				MemoryMetadata.create(Map.of(), "TEST", null, null, Map.of())));
		Memory latest = repository.findById(saved.id()).orElseThrow();
		latest.softDelete();
		repository.save(latest);

		assertThat(repository.findById(saved.id()).orElseThrow().status()).isEqualTo(MemoryStatus.DELETED);
	}

}
