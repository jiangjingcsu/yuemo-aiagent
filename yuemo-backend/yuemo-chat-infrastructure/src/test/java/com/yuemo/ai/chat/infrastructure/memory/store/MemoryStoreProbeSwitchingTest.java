package com.yuemo.ai.chat.infrastructure.memory.store;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.Lifecycle;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.MemorySection.VectorStoreSection;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;
import com.yuemo.ai.chat.infrastructure.memory.engine.ChromaEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.FileEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.registry.EmbeddingProviderRegistry;

/**
 * {@link MemoryStoreProbe#validateAndProbe} 范式分流（document/vector）回归测试。
 * <p>
 * 回归 bug：switchingToDocument 原先用「patches 是否含 {@code documentStore.} 前缀」判断，而前端 saveMemory
 * 全量提交时总是携带 documentStore.format/storePath（即使当前是 vector 模式），导致 vector 模式全量保存 （如切
 * chroma）被误判为 document 分支、绕过 chroma 探活，破坏「先验证后写入」契约。修复后按「目标生效范式」 （storageMode 三源合并）分流。
 * </p>
 * <p>
 * 探活是否被绕过以「是否抛出『未配置 embedding 模型』业务异常」区分：chroma 探活路径在 embedding 模型缺失时必抛 该异常；document
 * 分支仅校验目录后返回、不抛异常。
 * </p>
 */
@DisplayName("MemoryStoreProbe 范式分流")
class MemoryStoreProbeSwitchingTest {

	/** 基础 lifecycle（本测试不涉及其语义，仅占位补齐 MemorySection 必填字段） */
	private static final Lifecycle LIFECYCLE = new Lifecycle(0.2f, 30, 14, 0.9f, true, 0.85f);

	private static MemorySection memory(VectorStoreEngine engine, Map<String, String> chromaParams) {
		return new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null,
				new VectorStoreSection(engine, "store", chromaParams != null ? Map.of("chroma", chromaParams) : null),
				2000, null, LIFECYCLE, null, null);
	}

	private static BusinessConfigSnapshot snapshot(MemorySection memory) {
		return new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of());
	}

	/** 构造探活器：当前生效配置 = current、yml 默认 = yml；embedding 模型未配置（mock 默认返回 null） */
	private static MemoryStoreProbe probe(BusinessConfigSnapshot current, BusinessConfigSnapshot yml) {
		BusinessConfigHolder holder = mock(BusinessConfigHolder.class);
		when(holder.current()).thenReturn(current);
		when(holder.ymlDefaults()).thenReturn(yml);
		return new MemoryStoreProbe(mock(EmbeddingProviderRegistry.class), holder, new MemoryStoreEngines(
				List.of(new FileEngineModule(), new ChromaEngineModule(mock(ChromaClientFactory.class)))));
	}

	/** 构造 patches（允许 null 值表示删除字段；Map.of 不支持 null 故用 HashMap） */
	private static Map<String, Object> patches(Object... kv) {
		Map<String, Object> map = new HashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			map.put(kv[i].toString(), kv[i + 1]);
		}
		return map;
	}

	@Test
	@DisplayName("vector 模式全量提交（含 documentStore.* 字段）切 chroma：不被前缀误入文档分支，仍走 chroma 探活")
	void vector_full_patch_with_document_fields_still_probes_chroma() {
		BusinessConfigSnapshot current = snapshot(memory(VectorStoreEngine.FILE, null));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		// 模拟前端 saveMemory 全量提交：storageMode=vector + documentStore.* +
		// vectorStore.engine=chroma
		Map<String, Object> patches = patches("storageMode", "vector", "documentStore.format", "markdown",
				"documentStore.storePath", null, "vectorStore.engine", "chroma", "vectorStore.engineParams.chroma.url",
				"http://host:8000");

		// 若被 document 分支拦截则直接返回不抛异常；走 chroma 探活路径则因 embedding 模型缺失抛业务异常
		assertThatThrownBy(() -> probe(current, yml).validateAndProbe(patches)).isInstanceOf(BusinessException.class)
			.hasMessageContaining("未配置 embedding 模型");
	}

	@Test
	@DisplayName("目标范式为 document（含 vectorStore.engine=chroma 字段）：走文档校验，不探 chroma")
	void document_target_skips_chroma_probe() {
		BusinessConfigSnapshot current = snapshot(memory(VectorStoreEngine.FILE, null));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		// 目标范式 document，storePath 指向 tmpdir（避免真实创建家目录）；即便同时带 chroma 相关字段也不探 chroma
		Map<String, Object> patches = patches("storageMode", "document", "documentStore.storePath",
				System.getProperty("java.io.tmpdir"), "vectorStore.engine", "chroma",
				"vectorStore.engineParams.chroma.url", "http://host:8000");

		assertThatCode(() -> probe(current, yml).validateAndProbe(patches)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("patches 未含 storageMode：目标范式回退当前生效值（当前 document 只改 documentStore.* 走文档校验）")
	void absent_storage_mode_falls_back_to_current() {
		BusinessConfigSnapshot current = snapshot(new MemorySection(true, true, null, MemoryStorageMode.DOCUMENT, null,
				new VectorStoreSection(VectorStoreEngine.FILE, "store", null), 2000, null, LIFECYCLE, null, null));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		Map<String, Object> patches = patches("documentStore.storePath", System.getProperty("java.io.tmpdir"));

		// 当前 document、仅改 documentStore.storePath：走文档校验，不抛异常
		assertThatCode(() -> probe(current, yml).validateAndProbe(patches)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("当前 chroma 显式切回 file（带 engineParams.chroma.* 字段）：按目标引擎判定不探活 chroma，不被故障 chroma 阻塞")
	void chroma_to_file_switch_skips_chroma_probe() {
		// 当前已是 chroma（模拟 chroma 不可达，探活必失败）；PATCH 显式 engine=file 逃生
		BusinessConfigSnapshot current = snapshot(memory(VectorStoreEngine.CHROMA,
				Map.of("url", "http://host:8000", "token", "token", "collection", "col")));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		Map<String, Object> patches = patches("vectorStore.engine", "file", "vectorStore.engineParams.chroma.url",
				"http://unreachable:8000");

		// 修复前：currentChroma && touchesChroma → 尝试连 chroma 抛异常阻塞写盘；修复后目标引擎为 file → 直接通过
		assertThatCode(() -> probe(current, yml).validateAndProbe(patches)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("当前 chroma 且 PATCH 未含 engine：修改 chroma 连接参数仍触发探活（目标引擎仍为 chroma）")
	void chroma_param_change_still_probes() {
		BusinessConfigSnapshot current = snapshot(memory(VectorStoreEngine.CHROMA,
				Map.of("url", "http://host:8000", "token", "token", "collection", "col")));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		Map<String, Object> patches = patches("vectorStore.engineParams.chroma.collection", "new-col");

		// 目标引擎 = currentEngine = chroma 且动了 chroma 连接参数 → 走 chroma 探活（embedding 缺失抛业务异常）
		assertThatThrownBy(() -> probe(current, yml).validateAndProbe(patches)).isInstanceOf(BusinessException.class)
			.hasMessageContaining("未配置 embedding 模型");
	}

}
