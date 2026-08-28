package com.yuemo.ai.chat.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.Environment;

import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.memory.store.ChromaClientFactory;
import com.yuemo.ai.chat.infrastructure.memory.engine.ChromaEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.FileEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.engine.MilvusEngineModule;

import tools.jackson.databind.ObjectMapper;

/**
 * 引擎连接参数字段元数据数据驱动测试：paramSchema 自动生成 FieldMeta（新增引擎零 metadata 改动）。
 */
@DisplayName("引擎参数字段元数据数据驱动")
class ChatSettingsMetadataProviderEngineParamsTest {

	/** 测试用基础目录：all() 计算路径字段默认值时需 WorkspaceLayout.baseDir()，锚定到临时目录避免依赖类加载时序 */
	@TempDir
	static Path tempDir;

	@BeforeAll
	static void anchorBaseDir() {
		WorkspaceLayout.resetBaseDirForTest(tempDir);
	}

	@Test
	@DisplayName("chroma 模块 paramSchema 生成 engineParams.chroma.* 字段，file 模块无参数字段")
	void engineParams_fields_derivedFromParamSchema() {
		MemoryStoreEngines engines = new MemoryStoreEngines(List.of(new FileEngineModule(),
				new ChromaEngineModule(mock(ChromaClientFactory.class)), new MilvusEngineModule()));
		ChatSettingsMetadataProvider provider = new ChatSettingsMetadataProvider(mock(Environment.class),
				mock(ObjectMapper.class), engines);

		List<String> paths = provider.all().stream().map(f -> f.path()).toList();

		assertThat(paths).contains("memory.vectorStore.engineParams.chroma.url",
				"memory.vectorStore.engineParams.chroma.token", "memory.vectorStore.engineParams.chroma.collection");
		// file 引擎无连接参数：不生成任何 engineParams.file.* 字段
		assertThat(paths.stream().filter(p -> p.startsWith("memory.vectorStore.engineParams.file."))).isEmpty();
	}

}