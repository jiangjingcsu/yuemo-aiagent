package com.yuemo.ai.chat.infrastructure.memory.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * {@link MemoryStore} 能力契约单元测试（文件引擎真实例 + 固定向量假模型，不启动 Spring 容器）。
 * <p>
 * Chroma 引擎为 {@code selfPersisting()=true} 纯常量语义且构造需真实连库（initializeImmediately），
 * 不做实例级单测；其能力实现由 Task 4 的引擎模块与编排层分支覆盖。
 * </p>
 */
@DisplayName("MemoryStore 能力契约")
class MemoryStoreCapabilityTest {

	/** 固定向量的假模型：所有文本/文档 embed 结果相同，维度 2（对齐 MemoryVectorStoreConfigInitTest 模式） */
	private EmbeddingModel fixedModel() {
		EmbeddingModel model = mock(EmbeddingModel.class);
		float[] vec = { 0.1f, 0.2f };
		when(model.embed(any(String.class))).thenReturn(vec);
		when(model.embed(any(Document.class))).thenReturn(vec);
		when(model.dimensions()).thenReturn(2);
		return model;
	}

	@Test
	@DisplayName("文件引擎不自持久化，exportAll 反映已存文档")
	void fileEngine_notSelfPersisting_andExportsAll() {
		AccessibleSimpleVectorStore store = new AccessibleSimpleVectorStore(fixedModel());
		assertThat(store.selfPersisting()).isFalse();
		assertThat(store.exportAll()).isEmpty();

		store.add(List.of(Document.builder().id("mem_x").text("内容").metadata(Map.of("type", "ENTITY")).build()));

		assertThat(store.exportAll()).hasSize(1);
		assertThat(store.exportAll().get(0).getId()).isEqualTo("mem_x");
		assertThat(store.exportAll().get(0).getText()).isEqualTo("内容");
	}

	@Test
	@DisplayName("文件引擎快照往返：exportTo 导出后 restoreFrom 恢复可主键直取")
	void fileEngine_snapshotRoundtrip() throws Exception {
		AccessibleSimpleVectorStore from = new AccessibleSimpleVectorStore(fixedModel());
		from.add(List.of(Document.builder().id("mem_x").text("快照内容").build()));

		File tmp = File.createTempFile("yuemo-capability", ".json");
		try {
			assertThat(from.exportTo(tmp)).isTrue();
			assertThat(tmp.length()).isGreaterThan(0);

			AccessibleSimpleVectorStore to = new AccessibleSimpleVectorStore(fixedModel());
			to.restoreFrom(tmp);
			assertThat(to.getDocument("mem_x")).isPresent();
			assertThat(to.getDocument("mem_x").get().getText()).isEqualTo("快照内容");
		}
		finally {
			tmp.delete();
		}
	}

}