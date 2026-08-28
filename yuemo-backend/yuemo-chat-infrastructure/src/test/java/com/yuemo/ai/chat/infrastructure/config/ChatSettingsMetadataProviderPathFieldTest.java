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

import com.yuemo.ai.chat.domain.enums.ConfigFieldType;
import com.yuemo.ai.chat.domain.model.configuration.FieldMeta;
import com.yuemo.ai.chat.infrastructure.layout.WorkspaceLayout;
import com.yuemo.ai.chat.infrastructure.memory.store.ChromaClientFactory;
import com.yuemo.ai.chat.infrastructure.memory.engine.ChromaEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.FileEngineModule;
import com.yuemo.ai.chat.infrastructure.memory.engine.MemoryStoreEngines;
import com.yuemo.ai.chat.infrastructure.memory.engine.MilvusEngineModule;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 路径类字段元数据类型声明测试。
 * <p>
 * 验证后端宿主机文件路径字段以 {@link ConfigFieldType#PATH} 声明（前端据此渲染只读输入框 + 目录选择按钮），
 * 容器内路径字段（sandbox.workspaceRoot）保持 STRING（本地目录选择器语义不适用）。
 * </p>
 * <p>
 * 不调 {@code init()}：它会触发全部必填 yml 的启动覆盖校验，与本测试无关；{@code all()} 对
 * {@code ymlDefaults == null} 安全（findYmlDefault 逐段判空），默认值直接回退到声明处的 fallback。
 * </p>
 */
@DisplayName("路径字段元数据类型声明（PATH）")
class ChatSettingsMetadataProviderPathFieldTest {

	/** 测试用 Jackson 3.x ObjectMapper（与生产 Spring 容器注入的实例行为一致） */
	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	/** 测试用引擎注册表（含全部引擎模块，避免 all() 遍历枚举遇缺注册抛异常；路径断言与之无关） */
	private static final MemoryStoreEngines ENGINES = new MemoryStoreEngines(List.of(new FileEngineModule(),
			new ChromaEngineModule(mock(ChromaClientFactory.class)), new MilvusEngineModule()));

	/** 测试用基础目录：all() 计算路径字段默认值时需 WorkspaceLayout.baseDir()，锚定到临时目录避免依赖类加载时序 */
	@TempDir
	static Path tempDir;

	@BeforeAll
	static void anchorBaseDir() {
		WorkspaceLayout.resetBaseDirForTest(tempDir);
	}

	@Test
	@DisplayName("memory 两个存储目录字段声明为 PATH（前端渲染只读+目录选择）")
	void memory_store_paths_should_be_path_type() {
		ChatSettingsMetadataProvider provider = new ChatSettingsMetadataProvider(mock(Environment.class), OBJECT_MAPPER,
				ENGINES);

		FieldMeta documentPath = findByPath(provider.all(), "memory.documentStore.storePath");
		FieldMeta vectorPath = findByPath(provider.all(), "memory.vectorStore.storePath");

		assertThat(documentPath).isNotNull();
		assertThat(documentPath.type()).isEqualTo(ConfigFieldType.PATH);
		assertThat(vectorPath).isNotNull();
		assertThat(vectorPath.type()).isEqualTo(ConfigFieldType.PATH);
	}

	@Test
	@DisplayName("sandbox.workspaceRoot 保持 STRING（容器内路径不适用本地目录选择）")
	void sandbox_workspace_root_should_stay_string() {
		ChatSettingsMetadataProvider provider = new ChatSettingsMetadataProvider(mock(Environment.class), OBJECT_MAPPER,
				ENGINES);

		FieldMeta workspaceRoot = findByPath(provider.all(), "tools.sandbox.workspaceRoot");

		assertThat(workspaceRoot).isNotNull();
		assertThat(workspaceRoot.type()).isEqualTo(ConfigFieldType.STRING);
	}

	/** 按字段路径查找元数据（找不到返回 null，由调用方断言） */
	private static FieldMeta findByPath(List<FieldMeta> metas, String path) {
		return metas.stream().filter(m -> path.equals(m.path())).findFirst().orElse(null);
	}

}
