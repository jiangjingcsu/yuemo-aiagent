package com.yuemo.ai.chat.infrastructure.memory.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.engine.ChromaEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.FileEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.registry.EmbeddingProviderRegistry;

/**
 * {@link MemoryVectorStoreConfig#reload()} embedding 模型热切换测试。
 * <p>
 * 对齐需求「同模型免重建 + 新模型先探活」：
 * <ul>
 * <li>探活（先）：{@code reloadAndProbe()} 重建全部实例并探活默认模型，失败保留旧模型旧索引（currentStore 不变、sidecar
 * 不变）</li>
 * <li>签名比对（后）：目标签名 == sidecar 签名 → 跳过索引重建（仅刷新实例，返回 false）</li>
 * <li>两道均通过：新模型建新 store 重嵌入全部旧文档 → 替换 currentStore → 持久化 → 更新 sidecar</li>
 * </ul>
 * </p>
 */
@DisplayName("MemoryVectorStoreConfig embedding 模型热切换")
class MemoryVectorStoreConfigReloadTest {

	private static final String PROVIDER = "ollama";

	private static final String MODEL_A = "model-a";

	private static final String MODEL_B = "model-b";

	/**
	 * 模型签名 = memory.embeddingModel 的
	 * provider|model（EmbeddingProviderRegistry.currentSignature）
	 */
	private static final String SIG_A = PROVIDER + "|" + MODEL_A;

	private static final String SIG_B = PROVIDER + "|" + MODEL_B;

	private Path storeDir;

	private BusinessConfigHolder configHolder;

	private EmbeddingProviderRegistry embeddingRegistry;

	private MemoryStoreRegistry storeRegistry;

	private AtomicVectorStoreWriter atomicWriter;

	private MemoryStoreEngines engines;

	private MemoryVectorStoreConfig storeConfig;

	private AccessibleSimpleVectorStore oldStore;

	private EmbeddingModel modelA;

	private EmbeddingModel modelB;

	@BeforeEach
	void setUp() throws Exception {
		storeDir = Files.createTempDirectory("yuemo-store-reload");

		configHolder = mock(BusinessConfigHolder.class);
		embeddingRegistry = mock(EmbeddingProviderRegistry.class);
		storeRegistry = new MemoryStoreRegistry(configHolder);
		atomicWriter = mock(AtomicVectorStoreWriter.class);
		engines = new MemoryStoreEngines(
				List.of(new FileEngineModule(), new ChromaEngineModule(mock(ChromaClientFactory.class))));

		modelA = fixedModel(1.0f, 0.0f);
		modelB = fixedModel(0.0f, 1.0f);
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(modelA);

		storeConfig = new MemoryVectorStoreConfig(configHolder, embeddingRegistry, storeRegistry, atomicWriter,
				engines);

		// 旧库：旧模型写入两条记忆，并注入 registry（绕过 @PostConstruct 直接构造）
		oldStore = new AccessibleSimpleVectorStore(modelA);
		oldStore.add(List.of(new Document("旧记忆一"), new Document("旧记忆二")));
		storeRegistry.replace(oldStore);

		writeSidecar(SIG_A);
	}

	@Test
	void 同模型跳过索引重建() throws Exception {
		stubConfig();
		when(embeddingRegistry.reloadAndProbe()).thenReturn(modelA);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_A); // 与 sidecar 相同

		boolean reloaded = storeConfig.reload();

		assertThat(reloaded).isFalse();
		// 实例已探活刷新，但签名相同 → 跳过索引重建
		verify(embeddingRegistry).reloadAndProbe();
		assertThat(storeRegistry.currentStore()).isSameAs(oldStore);
		assertThat(readSidecar()).isEqualTo(SIG_A);
	}

	@Test
	void 新模型探活失败保留旧模型旧索引() throws Exception {
		stubConfig();
		when(embeddingRegistry.reloadAndProbe()).thenThrow(new RuntimeException("模型不可用"));

		boolean reloaded = storeConfig.reload();

		assertThat(reloaded).isFalse();
		assertThat(storeRegistry.currentStore()).isSameAs(oldStore);
		assertThat(readSidecar()).isEqualTo(SIG_A);
	}

	@Test
	void 新模型可用时重建并切换存储() throws Exception {
		stubConfig(true);
		when(embeddingRegistry.reloadAndProbe()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B); // 与 sidecar SIG_A
																		// 不同

		boolean reloaded = storeConfig.reload();

		assertThat(reloaded).isTrue();
		assertThat(storeRegistry.currentStore()).isNotSameAs(oldStore);
		// 新 store 已用新模型重嵌入全部旧文档
		assertThat(currentFileStore().getAllDocuments()).hasSize(2);
		verify(modelB, atLeast(2)).embed(any(Document.class));
		verify(atomicWriter).forceFlush();
		// sidecar 已更新为新模型签名
		assertThat(readSidecar()).isEqualTo(SIG_B);
	}

	@Test
	void 开关关闭时切换模型但保留旧向量不重嵌入() throws Exception {
		stubConfig(false);
		when(embeddingRegistry.reloadAndProbe()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B); // 与 sidecar SIG_A
																		// 不同

		boolean reloaded = storeConfig.reload();

		assertThat(reloaded).isTrue();
		assertThat(storeRegistry.currentStore()).isNotSameAs(oldStore);
		// 旧文档仍存在（经 save/load 迁移保留旧向量），且未调用新模型重新向量化
		assertThat(currentFileStore().getAllDocuments()).hasSize(2);
		verify(modelB, never()).embed(any(Document.class));
		verify(atomicWriter).forceFlush();
		// sidecar 已更新为新模型签名（标记迁移完成）
		assertThat(readSidecar()).isEqualTo(SIG_B);
	}

	@Test
	void 重嵌入中途失败回滚注册中心生效模型并保留旧索引() throws Exception {
		stubConfig(true);
		when(embeddingRegistry.reloadAndProbe()).thenReturn(modelB);
		// 先返回旧签名（回滚捕获），再返回新签名（探活后），模拟 reloadAndProbe 已替换引用
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_A, SIG_B);
		// 探活只验证单条文本，全量重嵌入（逐文档 embed）中途失败
		doThrow(new RuntimeException("维度不匹配")).when(modelB).embed(any(Document.class));

		boolean reloaded = storeConfig.reload();

		assertThat(reloaded).isFalse();
		assertThat(storeRegistry.currentStore()).isSameAs(oldStore);
		// 注册中心生效模型/签名已回滚到旧值，保证「旧模型+旧索引」引用一致
		verify(embeddingRegistry).restoreEffective(modelA, SIG_A);
		assertThat(readSidecar()).isEqualTo(SIG_A);
	}

	// ==================== 工具方法 ====================

	/** 让配置持有 memory 段（storePath 指向临时目录；embeddingModel 选择由 registry mock 承载） */
	private void stubConfig() {
		stubConfig(true);
	}

	/** 同 {@link #stubConfig()}，可指定自动重新向量化开关（memory.autoRevectorizeOnModelChange） */
	private void stubConfig(Boolean autoRevectorize) {
		ChatSettings.MemorySection memory = new ChatSettings.MemorySection(true, autoRevectorize, null,
				MemoryStorageMode.VECTOR, null,
				new ChatSettings.MemorySection.VectorStoreSection(VectorStoreEngine.FILE, storeDir.toString(), null),
				null, null, null, null, null);
		when(configHolder.current())
			.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
	}

	/** engine=file 时 registry 中 store 必为文件引擎，断言文档数时转回具体类型访问 getAllDocuments */
	private AccessibleSimpleVectorStore currentFileStore() {
		return (AccessibleSimpleVectorStore) storeRegistry.currentStore();
	}

	/** 固定向量的假模型：所有文本/文档 embed 结果相同，维度 2 */
	private EmbeddingModel fixedModel(float a, float b) {
		EmbeddingModel model = mock(EmbeddingModel.class);
		float[] vec = { a, b };
		when(model.embed(any(Document.class))).thenReturn(vec);
		when(model.embed(any(String.class))).thenReturn(vec);
		when(model.dimensions()).thenReturn(2);
		return model;
	}

	private void writeSidecar(String signature) throws Exception {
		Files.writeString(sidecarFile(), signature, StandardCharsets.UTF_8);
	}

	private String readSidecar() throws Exception {
		Path file = sidecarFile();
		return Files.exists(file) ? Files.readString(file).trim() : null;
	}

	private Path sidecarFile() {
		return storeDir.resolve("vector-store.model");
	}

}
