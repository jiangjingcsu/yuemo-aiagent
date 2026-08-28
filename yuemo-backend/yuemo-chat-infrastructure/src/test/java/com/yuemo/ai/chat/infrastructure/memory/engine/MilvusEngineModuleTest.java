package com.yuemo.ai.chat.infrastructure.memory.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.exception.BusinessException;

/**
 * {@link MilvusEngineModule} 参数校验单元测试（不触发真实 gRPC 连接：校验先于建连）。
 * <p>
 * 连接/读写端到端探活依赖真实 Milvus 服务（gRPC 无法用 HTTP mock），留待集成验证（docker 起 milvus 后经
 * 前端「先验证后写入」路径走真实探活）。
 * </p>
 */
@DisplayName("Milvus 引擎模块参数校验")
class MilvusEngineModuleTest {

	private final MilvusEngineModule module = new MilvusEngineModule();

	@Test
	@DisplayName("paramSchema：url/username/password/collection 四参数，engine=milvus")
	void paramSchema_containsMilvusParams() {
		assertThat(module.engine()).isEqualTo(VectorStoreEngine.MILVUS);
		assertThat(module.paramSchema()).extracting(EngineParamMeta::key)
			.containsExactly("url", "username", "password", "collection");
	}

	@Test
	@DisplayName("build 缺 url：fail-fast 抛 IllegalStateException")
	void build_withoutUrl_failsFast() {
		assertThatThrownBy(() -> module.build(null, Map.of("collection", "memory")))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("engineParams.milvus.url");
	}

	@Test
	@DisplayName("probe 缺 url：抛业务异常（不写盘）")
	void probe_withoutUrl_throwsBusinessException() {
		assertThatThrownBy(() -> module.probe(null, Map.of())).isInstanceOf(BusinessException.class)
			.hasMessageContaining("url");
	}

	@Test
	@DisplayName("probe 有 url 但缺 embedding 模型：抛业务异常（最严格边界，与 chroma 对齐）")
	void probe_withoutEmbeddingModel_throwsBusinessException() {
		assertThatThrownBy(() -> module.probe(null, Map.of("url", "http://localhost:19530")))
			.isInstanceOf(BusinessException.class)
			.hasMessageContaining("embedding");
	}

	@Test
	@DisplayName("注册表覆盖：milvus 模块纳入后枚举全覆盖自检通过")
	void registry_coverageWithMilvus() {
		MemoryStoreEngines engines = new MemoryStoreEngines(
				List.of(new FileEngineModule(), new ChromaEngineModule(null), new MilvusEngineModule()));
		engines.verifyCoverage();
		assertThat(engines.of(VectorStoreEngine.MILVUS)).isInstanceOf(MilvusEngineModule.class);
	}

}