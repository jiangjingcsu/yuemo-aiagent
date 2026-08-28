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
 * 新会话默认权限模式（chat.permissionMode）字段元数据测试。
 * <p>
 * 验证该字段以 ENUM 类型声明、枚举值含 4 个合法 code、默认值 default，供前端「高级」tab 自动渲染下拉。 不调
 * {@code init()}：避免触发全部必填 yml 的启动覆盖校验，与本测试无关；{@code all()} 对 {@code ymlDefaults == null}
 * 安全（findYmlDefault 逐段判空），默认值直接回退到声明处的 fallback。
 * </p>
 */
@DisplayName("chat.permissionMode 全局权限模式字段元数据")
class ChatSettingsMetadataProviderPermissionModeTest {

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
	@DisplayName("chat.permissionMode 声明为 ENUM 且枚举值含全部 4 种权限模式 code")
	void permission_mode_should_be_enum_with_all_codes() {
		FieldMeta meta = find("chat.permissionMode");

		assertThat(meta).isNotNull();
		assertThat(meta.group()).isEqualTo("chat");
		assertThat(meta.type()).isEqualTo(ConfigFieldType.ENUM);
		assertThat(meta.enumValues()).containsExactly("default", "accept_edits", "plan", "bypass_permissions");
		assertThat(meta.subGroup()).isEqualTo("permissionMode");
	}

	@Test
	@DisplayName("chat.permissionMode 默认值为 default（新会话按规则评估）")
	void permission_mode_default_should_be_default() {
		FieldMeta meta = find("chat.permissionMode");

		assertThat(meta.defaultValue()).isEqualTo("default");
	}

	/** 按字段路径查找元数据（找不到返回 null，由调用方断言） */
	private static FieldMeta find(String path) {
		ChatSettingsMetadataProvider provider = new ChatSettingsMetadataProvider(mock(Environment.class), OBJECT_MAPPER,
				ENGINES);
		return provider.all().stream().filter(m -> path.equals(m.path())).findFirst().orElse(null);
	}

}
