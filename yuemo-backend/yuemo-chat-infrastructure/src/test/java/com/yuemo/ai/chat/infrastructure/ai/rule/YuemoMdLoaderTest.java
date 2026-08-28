package com.yuemo.ai.chat.infrastructure.ai.rule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 外部配置兼容 spec（YuemoMdLoader 扩展）的单元测试。
 *
 * <p>
 * 覆盖范围：
 * </p>
 * <ul>
 * <li>三开关组合：claudeCode 开 → CLAUDE.md；codex 开 → AGENTS.md；两开关独立判断互不影响</li>
 * <li>两开：CLAUDE.md + AGENTS.md + Yuemo.md 三文件叠加，顺序固定 CLAUDE → AGENTS → Yuemo</li>
 * <li>全关：跳过 CLAUDE.md/AGENTS.md，仅加载 Yuemo.md</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，@TempDir 构造项目目录 + mock {@link BusinessConfigPort} 控制三开关。 全局层来自真实
 * {@code ~/.yuemoagent/Yuemo.md}（测试机可能有），断言一律过滤 {@code scope == PROJECT} 隔离全局环境影响。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("外部根指令兼容加载（YuemoMdLoader）")
class YuemoMdLoaderTest {

	@TempDir
	Path cwd;

	@Mock
	private BusinessConfigPort configPort;

	private Workspace workspace;

	@BeforeEach
	void setUp() {
		workspace = Workspace.create("test-ws", cwd);
	}

	/** 按三开关构造 Loader（trae / claudeCode / codex 独立控制，null 视为 false） */
	private YuemoMdLoader newLoader(Boolean trae, Boolean claudeCode, Boolean codex) {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null, null,
				null, null, null, new ChatSettings.Compatibility(trae, claudeCode, codex), null, null);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(chat, null, null, null, null, null, List.of()));
		return new YuemoMdLoader(configPort);
	}

	/** 仅取项目级根指令（隔离测试机 ~/.yuemoagent/Yuemo.md 全局环境影响） */
	private List<YuemoMdDefinition> projectMd(YuemoMdLoader loader) {
		return loader.listYuemoMd(workspace)
			.stream()
			.filter(d -> d.scope() == ResourceScope.PROJECT)
			.collect(Collectors.toList());
	}

	@DisplayName("两开（claudeCode+codex）：CLAUDE.md + AGENTS.md + Yuemo.md 全部叠加，顺序与来源标识正确")
	@Test
	void should_load_all_root_files_when_both_switches_enabled() throws IOException {
		Files.writeString(cwd.resolve("CLAUDE.md"), "# claude instructions");
		Files.writeString(cwd.resolve("AGENTS.md"), "# codex agents");
		Files.writeString(cwd.resolve("Yuemo.md"), "# yuemo project");

		List<YuemoMdDefinition> files = projectMd(newLoader(null, true, true));

		assertThat(files).hasSize(3);
		assertThat(files.stream().map(YuemoMdDefinition::configSource)).containsExactly(ConfigSource.CLAUDE_CODE,
				ConfigSource.CODEX, ConfigSource.YUEMO);
		assertThat(files.get(0).location()).isEqualTo(cwd.resolve("CLAUDE.md").toAbsolutePath().normalize());
		assertThat(files.get(2).content()).isEqualTo("# yuemo project");
	}

	@DisplayName("仅开 codex：加载 AGENTS.md + Yuemo.md，跳过 CLAUDE.md")
	@Test
	void should_load_only_agents_md_when_only_codex_enabled() throws IOException {
		Files.writeString(cwd.resolve("CLAUDE.md"), "# claude instructions");
		Files.writeString(cwd.resolve("AGENTS.md"), "# codex agents");
		Files.writeString(cwd.resolve("Yuemo.md"), "# yuemo project");

		List<YuemoMdDefinition> files = projectMd(newLoader(null, false, true));

		assertThat(files).hasSize(2);
		assertThat(files.stream().map(YuemoMdDefinition::configSource)).containsExactly(ConfigSource.CODEX,
				ConfigSource.YUEMO);
	}

	@DisplayName("仅开 claudeCode：仅有 CLAUDE.md 时加载 1 条且来源为 Claude Code")
	@Test
	void should_load_only_claude_md_when_only_claude_enabled() throws IOException {
		Files.writeString(cwd.resolve("CLAUDE.md"), "# claude only");

		List<YuemoMdDefinition> files = projectMd(newLoader(false, true, false));

		assertThat(files).hasSize(1);
		assertThat(files.get(0).configSource()).isEqualTo(ConfigSource.CLAUDE_CODE);
	}

	@DisplayName("全关（null 视为关）：跳过 CLAUDE.md/AGENTS.md，仅加载 Yuemo.md")
	@Test
	void should_skip_external_md_when_all_switches_disabled() throws IOException {
		Files.writeString(cwd.resolve("CLAUDE.md"), "# claude instructions");
		Files.writeString(cwd.resolve("AGENTS.md"), "# codex agents");
		Files.writeString(cwd.resolve("Yuemo.md"), "# yuemo project");

		List<YuemoMdDefinition> files = projectMd(newLoader(null, null, null));

		assertThat(files).hasSize(1);
		assertThat(files.get(0).configSource()).isEqualTo(ConfigSource.YUEMO);
	}

}
