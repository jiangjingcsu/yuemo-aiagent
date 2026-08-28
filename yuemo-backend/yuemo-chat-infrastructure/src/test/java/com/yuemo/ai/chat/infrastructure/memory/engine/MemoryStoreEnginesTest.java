package com.yuemo.ai.chat.infrastructure.memory.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.infrastructure.memory.store.ChromaClientFactory;

/**
 * {@link MemoryStoreEngines} 注册表单元测试。
 * <p>
 * 覆盖两件事：按引擎查表；枚举全覆盖启动自检（替代原 buildStore switch 的编译期穷尽性检查 -- 新增 VectorStoreEngine
 * 常量而未注册对应模块时，启动即 fail-fast 而非运行期才暴露）。
 * </p>
 */
@DisplayName("向量引擎模块注册表")
class MemoryStoreEnginesTest {

	@Test
	@DisplayName("按引擎查表：file/chroma/milvus 均可获取模块，all() 按枚举序返回")
	void lookup_byEngine() {
		MemoryStoreEngines engines = new MemoryStoreEngines(List.of(new ChromaEngineModule(new ChromaClientFactory()),
				new FileEngineModule(), new MilvusEngineModule()));

		assertThat(engines.of(VectorStoreEngine.FILE)).isInstanceOf(FileEngineModule.class);
		assertThat(engines.of(VectorStoreEngine.CHROMA)).isInstanceOf(ChromaEngineModule.class);
		assertThat(engines.of(VectorStoreEngine.MILVUS)).isInstanceOf(MilvusEngineModule.class);
		assertThat(engines.all()).extracting(MemoryStoreEngineModule::engine)
			.containsExactly(VectorStoreEngine.FILE, VectorStoreEngine.CHROMA, VectorStoreEngine.MILVUS);
	}

	@Test
	@DisplayName("枚举全覆盖自检：缺模块的引擎在构造后校验即失败（fail-fast）")
	void missingModule_failsFast() {
		MemoryStoreEngines engines = new MemoryStoreEngines(List.of(new FileEngineModule()));
		assertThatThrownBy(() -> engines.verifyCoverage()).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("chroma");
	}

}