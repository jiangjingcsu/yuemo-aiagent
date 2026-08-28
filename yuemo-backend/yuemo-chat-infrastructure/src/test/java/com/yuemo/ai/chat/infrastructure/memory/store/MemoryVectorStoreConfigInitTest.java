package com.yuemo.ai.chat.infrastructure.memory.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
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
 * {@link MemoryVectorStoreConfig#init()} 启动初始化测试。
 * <p>
 * 对齐「重嵌入失败不中断启动」要求：
 * <ul>
 * <li>sidecar 签名 == 当前签名 → 不重嵌入，仅补写 sidecar</li>
 * <li>签名不一致且重嵌入成功 → 更新 sidecar 为新签名</li>
 * <li>签名不一致且重嵌入失败（如本地 Ollama 未启动）→ 不抛异常、保留文件旧索引、sidecar 保持旧签名（下次启动重试）</li>
 * </ul>
 * </p>
 */
@DisplayName("MemoryVectorStoreConfig 启动初始化")
class MemoryVectorStoreConfigInitTest {

	private static final String PROVIDER = "ollama";

	private static final String MODEL_A = "model-a";

	private static final String MODEL_B = "model-b";

	private static final String SIG_A = PROVIDER + "|" + MODEL_A;

	private static final String SIG_B = PROVIDER + "|" + MODEL_B;

	private Path storeDir;

	private BusinessConfigHolder configHolder;

	private EmbeddingProviderRegistry embeddingRegistry;

	private MemoryStoreRegistry storeRegistry;

	private AtomicVectorStoreWriter atomicWriter;

	private MemoryStoreEngines engines;

	private MemoryVectorStoreConfig storeConfig;

	private EmbeddingModel modelA;

	private EmbeddingModel modelB;

	@BeforeEach
	void setUp() throws Exception {
		storeDir = Files.createTempDirectory("yuemo-store-init");

		configHolder = mock(BusinessConfigHolder.class);
		embeddingRegistry = mock(EmbeddingProviderRegistry.class);
		storeRegistry = new MemoryStoreRegistry(configHolder);
		atomicWriter = mock(AtomicVectorStoreWriter.class);
		engines = new MemoryStoreEngines(
				List.of(new FileEngineModule(), new ChromaEngineModule(mock(ChromaClientFactory.class))));

		modelA = fixedModel(1.0f, 0.0f);
		modelB = fixedModel(0.0f, 1.0f);

		storeConfig = new MemoryVectorStoreConfig(configHolder, embeddingRegistry, storeRegistry, atomicWriter,
				engines);

		stubConfig();
		// 旧库：旧模型写入两条记忆并持久化到文件
		AccessibleSimpleVectorStore oldStore = new AccessibleSimpleVectorStore(modelA);
		oldStore.add(List.of(new Document("旧记忆一"), new Document("旧记忆二")));
		oldStore.save(getStoreFile().toFile());
	}

	@Test
	void 签名一致不重嵌入仅补写sidecar() throws Exception {
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B);
		writeSidecar(SIG_B); // 与当前签名一致，不触发重嵌入

		storeConfig.init();

		assertThat(readSidecar()).isEqualTo(SIG_B);
		assertThat(storeRegistry.currentStore()).isNotNull();
	}

	@Test
	void 签名不一致重嵌入成功更新sidecar() throws Exception {
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B);
		writeSidecar(SIG_A); // 旧签名，触发重嵌入

		storeConfig.init();

		assertThat(readSidecar()).isEqualTo(SIG_B);
		assertThat(currentFileStore().getAllDocuments()).hasSize(2);
	}

	@Test
	void 开关关闭时启动保留旧向量不重嵌入() throws Exception {
		stubConfig(false);
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B);
		writeSidecar(SIG_A); // 旧签名

		storeConfig.init();

		// sidecar 更新为新签名（标记迁移完成），文档保留（旧向量不重算）
		assertThat(readSidecar()).isEqualTo(SIG_B);
		assertThat(currentFileStore().getAllDocuments()).hasSize(2);
		verify(modelB, never()).embed(any(Document.class));
	}

	@Test
	void 签名不一致重嵌入失败保留旧索引不中断启动() throws Exception {
		// 新模型 embed 抛异常，模拟本地 Ollama 未启动
		when(modelB.embed(any(Document.class))).thenThrow(new RuntimeException("Connection refused: localhost:11434"));
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(modelB);
		when(embeddingRegistry.currentSignature()).thenReturn(SIG_B);
		writeSidecar(SIG_A); // 旧签名，触发重嵌入

		assertThatCode(() -> storeConfig.init()).doesNotThrowAnyException();

		// 保留文件旧索引，sidecar 保持旧签名（下次启动重试）
		assertThat(currentFileStore().getAllDocuments()).hasSize(2);
		assertThat(readSidecar()).isEqualTo(SIG_A);
	}

	@Test
	void 未选择模型跳过初始化() {
		when(embeddingRegistry.getSelectedEmbeddingModel()).thenReturn(null);

		storeConfig.init();

		assertThat(storeRegistry.currentStore()).isNull();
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

	private Path getStoreFile() {
		return storeDir.resolve("vector-store.json");
	}

	private void writeSidecar(String signature) throws Exception {
		Files.writeString(storeDir.resolve("vector-store.model"), signature, StandardCharsets.UTF_8);
	}

	private String readSidecar() throws Exception {
		Path file = storeDir.resolve("vector-store.model");
		return Files.exists(file) ? Files.readString(file).trim() : null;
	}

}
