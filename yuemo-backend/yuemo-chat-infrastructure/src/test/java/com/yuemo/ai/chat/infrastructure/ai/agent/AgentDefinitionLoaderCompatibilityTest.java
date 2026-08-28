package com.yuemo.ai.chat.infrastructure.ai.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 外部配置兼容 spec（AgentDefinitionLoader 扩展）的单元测试。
 *
 * <p>
 * 覆盖范围：
 * </p>
 * <ul>
 * <li>三开关组合：仅 trae 开 → 只扫 .trae/agents；仅 claudeCode 开 → 只扫 .claude/agents；全开 → 全部叠加</li>
 * <li>全关（null 视为关）：仅加载 .yuemoagent/agents</li>
 * <li>外部格式容错：Trae agents 的 tools/model 等 yuemo 无对应机制的 frontmatter 字段自动忽略</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，@TempDir 构造项目目录 + mock {@link BusinessConfigPort} 控制三开关。 agents
 * 段需非 null（parseContent 的 resolveDefaultMaxSteps 依赖）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("外部 Agent 兼容加载（AgentDefinitionLoader）")
class AgentDefinitionLoaderCompatibilityTest {

	@TempDir
	Path cwd;

	@Mock
	private BusinessConfigPort configPort;

	/** 按三开关构造 Loader（trae / claudeCode / codex 独立控制，null 视为 false） */
	private AgentDefinitionLoader newLoader(Boolean trae, Boolean claudeCode, Boolean codex) {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null, null,
				null, null, null, new ChatSettings.Compatibility(trae, claudeCode, codex), null, null);
		when(configPort.current()).thenReturn(new BusinessConfigSnapshot(chat, null, null,
				new ChatSettings.AgentsSection(50), null, null, List.of()));
		return new AgentDefinitionLoader(configPort);
	}

	private void write(Path path, String content) throws IOException {
		Files.createDirectories(path.getParent());
		Files.writeString(path, content);
	}

	@DisplayName("全开：Trae + Claude Code + yuemo 项目级全部加载，顺序为外部在前 yuemo 项目级在后")
	@Test
	void should_load_all_agent_sources_when_both_switches_enabled() throws IOException {
		write(cwd.resolve(".trae/agents/trae-a.md"), "---\ndescription: trae agent\n---\ntrae prompt");
		write(cwd.resolve(".claude/agents/claude-a.md"), "---\ndescription: claude agent\n---\nclaude prompt");
		write(cwd.resolve(".yuemoagent/agents/own.md"), "---\ndescription: own agent\n---\nown prompt");

		List<AgentDefinition> agents = newLoader(true, true, null).loadProject(cwd);

		assertThat(agents).hasSize(3);
		// 外部在前、yuemo 项目级在后：Registry 按放入顺序覆盖同名，yuemo 项目级胜出
		assertThat(agents.stream().map(AgentDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.CLAUDE_CODE, ConfigSource.YUEMO);
	}

	@DisplayName("仅开 trae：只扫 .trae/agents，跳过 .claude/agents")
	@Test
	void should_load_only_trae_agents_when_only_trae_enabled() throws IOException {
		write(cwd.resolve(".trae/agents/trae-a.md"), "---\ndescription: trae agent\n---\ntrae prompt");
		write(cwd.resolve(".claude/agents/claude-a.md"), "---\ndescription: claude agent\n---\nclaude prompt");
		write(cwd.resolve(".yuemoagent/agents/own.md"), "---\ndescription: own agent\n---\nown prompt");

		List<AgentDefinition> agents = newLoader(true, false, null).loadProject(cwd);

		assertThat(agents).hasSize(2);
		assertThat(agents.stream().map(AgentDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.YUEMO);
	}

	@DisplayName("仅开 claudeCode：只扫 .claude/agents，跳过 .trae/agents")
	@Test
	void should_load_only_claude_agents_when_only_claude_enabled() throws IOException {
		write(cwd.resolve(".trae/agents/trae-a.md"), "---\ndescription: trae agent\n---\ntrae prompt");
		write(cwd.resolve(".claude/agents/claude-a.md"), "---\ndescription: claude agent\n---\nclaude prompt");
		write(cwd.resolve(".yuemoagent/agents/own.md"), "---\ndescription: own agent\n---\nown prompt");

		List<AgentDefinition> agents = newLoader(false, true, null).loadProject(cwd);

		assertThat(agents).hasSize(2);
		assertThat(agents.stream().map(AgentDefinition::configSource)).containsExactly(ConfigSource.CLAUDE_CODE,
				ConfigSource.YUEMO);
	}

	@DisplayName("全关（null 视为关）：跳过外部目录，仅加载 yuemo 项目级 Agent")
	@Test
	void should_skip_external_agents_when_all_switches_disabled() throws IOException {
		write(cwd.resolve(".trae/agents/trae-a.md"), "---\ndescription: trae agent\n---\ntrae prompt");
		write(cwd.resolve(".yuemoagent/agents/own.md"), "---\ndescription: own agent\n---\nown prompt");

		List<AgentDefinition> agents = newLoader(null, null, null).loadProject(cwd);

		assertThat(agents).hasSize(1);
		assertThat(agents.get(0).configSource()).isEqualTo(ConfigSource.YUEMO);
	}

	@DisplayName("外部格式容错：Trae 的 tools/model 字段自动忽略，仅解析 yuemo 认识的字段")
	@Test
	void should_ignore_unknown_frontmatter_fields_of_external_agents() throws IOException {
		String traeFormat = """
				---
				description: trae 带多余字段
				tools:
				  - Read
				  - Edit
				model: claude-sonnet-4
				---
				prompt body
				""";
		write(cwd.resolve(".trae/agents/rich.md"), traeFormat);

		List<AgentDefinition> agents = newLoader(true, false, null).loadProject(cwd);

		assertThat(agents).hasSize(1);
		assertThat(agents.get(0).description()).isEqualTo("trae 带多余字段");
		assertThat(agents.get(0).systemPrompt()).isEqualTo("prompt body");
	}

}
