package com.yuemo.ai.chat.infrastructure.memory.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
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
 * {@link MemoryStoreProbe#effectiveParams} 探活目标参数合并逻辑单元测试（chroma 引擎示例）。
 * <p>
 * 语义对齐 {@code patchSegmentAndSave} 的字段级合并：patches 覆盖 -> null 删除回退 yml 默认 -> 兜底当前生效值
 * （current() 已含 yml 默认 + settings.json 覆盖）。engineParams 为按引擎命名空间的通用参数袋，
 * 合并逻辑与具体引擎无关（chroma 仅作为有参引擎的测试样本）。
 * </p>
 */
@DisplayName("MemoryStoreProbe 探活目标参数合并")
class MemoryStoreProbeEffectiveParamsTest {

	private static final Lifecycle LIFECYCLE = new Lifecycle(0.2f, 30, 14, 0.9f, true, 0.85f);

	private static Map<String, String> chromaParams(String url, String token, String collection) {
		Map<String, String> params = new HashMap<>();
		if (url != null)
			params.put("url", url);
		if (token != null)
			params.put("token", token);
		if (collection != null)
			params.put("collection", collection);
		return params;
	}

	private static MemorySection memory(VectorStoreEngine engine, Map<String, String> chromaParams) {
		return new MemorySection(true, true, null, MemoryStorageMode.VECTOR, null,
				new VectorStoreSection(engine, "store", chromaParams != null ? Map.of("chroma", chromaParams) : null),
				2000, null, LIFECYCLE, null, null);
	}

	private static BusinessConfigSnapshot snapshot(MemorySection memory) {
		return new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of());
	}

	@Test
	@DisplayName("已在 chroma 只改 collection（增量 PATCH）：url 沿用当前生效值，不误判未配置")
	void merge_uses_current_url_when_only_collection_patched() throws Exception {
		BusinessConfigSnapshot current = snapshot(
				memory(VectorStoreEngine.CHROMA, chromaParams("http://host:8000", null, "col-a")));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		assertThat(effective(patches("vectorStore.engineParams.chroma.collection", "col-b"), current, yml, "url"))
			.isEqualTo("http://host:8000");
		assertThat(
				effective(patches("vectorStore.engineParams.chroma.collection", "col-b"), current, yml, "collection"))
			.isEqualTo("col-b");
	}

	@Test
	@DisplayName("已存 chroma 连接后单独切 vectorStore.engine=chroma：url 沿用已存的当前生效值")
	void merge_uses_current_url_when_only_engine_patched() throws Exception {
		BusinessConfigSnapshot current = snapshot(
				memory(VectorStoreEngine.FILE, chromaParams("http://saved:8000", "tk", "col")));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		assertThat(effective(patches("vectorStore.engine", "chroma"), current, yml, "url"))
			.isEqualTo("http://saved:8000");
		assertThat(effective(patches("vectorStore.engine", "chroma"), current, yml, "token")).isEqualTo("tk");
	}

	@Test
	@DisplayName("patches 带完整连接参数：优先使用 patches 值")
	void merge_prefers_patch_values() throws Exception {
		BusinessConfigSnapshot current = snapshot(
				memory(VectorStoreEngine.CHROMA, chromaParams("http://old:8000", "old", "old")));
		BusinessConfigSnapshot yml = snapshot(memory(VectorStoreEngine.FILE, null));

		Map<String, Object> patch = patches("vectorStore.engineParams.chroma.url", "http://new:8000",
				"vectorStore.engineParams.chroma.token", "new", "vectorStore.engineParams.chroma.collection",
				"new-col");

		assertThat(effective(patch, current, yml, "url")).isEqualTo("http://new:8000");
		assertThat(effective(patch, current, yml, "token")).isEqualTo("new");
		assertThat(effective(patch, current, yml, "collection")).isEqualTo("new-col");
	}

	@Test
	@DisplayName("null 删除 url：回退 yml 默认值")
	void merge_null_patch_falls_back_to_yml() throws Exception {
		BusinessConfigSnapshot current = snapshot(
				memory(VectorStoreEngine.CHROMA, chromaParams("http://cur:8000", null, "col")));
		BusinessConfigSnapshot yml = snapshot(
				memory(VectorStoreEngine.FILE, chromaParams("http://yml:8000", null, "col")));

		assertThat(effective(patches("vectorStore.engineParams.chroma.url", null), current, yml, "url"))
			.isEqualTo("http://yml:8000");
	}

	@Test
	@DisplayName("yml 提供默认参数且 patches 未涉及：生效值含 yml 默认")
	void merge_includes_yml_defaults() throws Exception {
		BusinessConfigSnapshot current = snapshot(memory(VectorStoreEngine.FILE, null));
		BusinessConfigSnapshot yml = snapshot(
				memory(VectorStoreEngine.FILE, chromaParams("http://yml:8000", null, "memory")));

		Map<String, String> merged = effective(patches("vectorStore.engine", "chroma"), current, yml);
		assertThat(merged.get("url")).isEqualTo("http://yml:8000");
		assertThat(merged.get("collection")).isEqualTo("memory");
	}

	/** 反射调用 effectiveParams 并读取合并结果 */
	private static Map<String, String> effective(Map<String, Object> patches, BusinessConfigSnapshot current,
			BusinessConfigSnapshot yml) throws Exception {
		BusinessConfigHolder holder = mock(BusinessConfigHolder.class);
		when(holder.current()).thenReturn(current);
		when(holder.ymlDefaults()).thenReturn(yml);
		MemoryStoreProbe probe = new MemoryStoreProbe(mock(EmbeddingProviderRegistry.class), holder,
				new MemoryStoreEngines(
						List.of(new FileEngineModule(), new ChromaEngineModule(mock(ChromaClientFactory.class)))));
		Method m = MemoryStoreProbe.class.getDeclaredMethod("effectiveParams", Map.class, VectorStoreEngine.class);
		m.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<String, String> result = (Map<String, String>) m.invoke(probe, patches, VectorStoreEngine.CHROMA);
		return result;
	}

	private static String effective(Map<String, Object> patches, BusinessConfigSnapshot current,
			BusinessConfigSnapshot yml, String key) throws Exception {
		return effective(patches, current, yml).get(key);
	}

	/** 构造 patches（允许 null 值表示删除字段；Map.of 不支持 null 故用 HashMap） */
	private static Map<String, Object> patches(Object... kv) {
		Map<String, Object> map = new HashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			map.put(kv[i].toString(), kv[i + 1]);
		}
		return map;
	}

}