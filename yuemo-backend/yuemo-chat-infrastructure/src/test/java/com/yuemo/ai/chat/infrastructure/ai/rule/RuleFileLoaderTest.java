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
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 外部配置兼容 spec（RuleFileLoader 扩展）的单元测试。
 *
 * <p>
 * 覆盖范围：
 * </p>
 * <ul>
 * <li>三开关组合：仅 trae 开 → 只扫 .trae/rules；仅 claudeCode 开 → 只扫 .claude/rules；全开 → 全部叠加；全关 →
 * 跳过外部</li>
 * <li>frontmatter 剥离：description 转单行「适用条件」头注；匹配字段按工具区分（Trae 读 globs，Claude Code 读
 * paths）</li>
 * <li>无 frontmatter：纯 markdown 降级原样加载</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，@TempDir 构造项目目录树 + mock {@link BusinessConfigPort} 控制三开关。
 * 全局层来自真实 {@code ~/.yuemoagent/rules}（测试机可能有），断言一律过滤 {@code scope == PROJECT} 隔离全局环境影响。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("外部规则兼容加载（RuleFileLoader）")
class RuleFileLoaderTest {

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
	private RuleFileLoader newLoader(Boolean trae, Boolean claudeCode, Boolean codex) {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null, null,
				null, null, null, new ChatSettings.Compatibility(trae, claudeCode, codex), null, null);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(chat, null, null, null, null, null, List.of()));
		return new RuleFileLoader(configPort);
	}

	/** 仅取项目级规则（隔离测试机 ~/.yuemoagent/rules 全局环境影响） */
	private List<RuleDefinition> projectRules(RuleFileLoader loader) {
		return loader.listRules(workspace)
			.stream()
			.filter(r -> r.scope() == ResourceScope.PROJECT)
			.collect(Collectors.toList());
	}

	private void write(Path path, String content) throws IOException {
		Files.createDirectories(path.getParent());
		Files.writeString(path, content);
	}

	@DisplayName("全开：Trae 嵌套 + Claude 平铺 + yuemo 项目规则全部叠加，来源标识正确")
	@Test
	void should_load_all_sources_when_both_switches_enabled() throws IOException {
		write(cwd.resolve(".trae/rules/trae-a.md"), "# trae a");
		write(cwd.resolve(".trae/rules/sub/trae-b.md"), "# trae b");
		write(cwd.resolve(".claude/rules/claude-a.md"), "# claude a");
		write(cwd.resolve(".yuemoagent/rules/own.md"), "# own");

		List<RuleDefinition> rules = projectRules(newLoader(true, true, null));

		assertThat(rules).hasSize(4);
		assertThat(rules.stream().map(RuleDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.TRAE, ConfigSource.CLAUDE_CODE, ConfigSource.YUEMO);
		// Trae 目录按全路径字典序（sub\trae-b.md < trae-a.md，子目录在前），顺序稳定确定
		assertThat(rules.stream().map(RuleDefinition::name)).containsExactly("trae-b", "trae-a", "claude-a", "own");
		// location 记录真实绝对路径（拼装层展示用）
		assertThat(rules.get(0).location())
			.isEqualTo(cwd.resolve(".trae/rules/sub/trae-b.md").toAbsolutePath().normalize());
	}

	@DisplayName("仅开 trae：只扫 .trae/rules，跳过 .claude/rules")
	@Test
	void should_load_only_trae_when_only_trae_enabled() throws IOException {
		write(cwd.resolve(".trae/rules/trae-a.md"), "# trae a");
		write(cwd.resolve(".claude/rules/claude-a.md"), "# claude a");
		write(cwd.resolve(".yuemoagent/rules/own.md"), "# own");

		List<RuleDefinition> rules = projectRules(newLoader(true, false, null));

		assertThat(rules).hasSize(2);
		assertThat(rules.stream().map(RuleDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.YUEMO);
	}

	@DisplayName("仅开 claudeCode：只扫 .claude/rules，跳过 .trae/rules")
	@Test
	void should_load_only_claude_when_only_claude_enabled() throws IOException {
		write(cwd.resolve(".trae/rules/trae-a.md"), "# trae a");
		write(cwd.resolve(".claude/rules/claude-a.md"), "# claude a");
		write(cwd.resolve(".yuemoagent/rules/own.md"), "# own");

		List<RuleDefinition> rules = projectRules(newLoader(false, true, null));

		assertThat(rules).hasSize(2);
		assertThat(rules.stream().map(RuleDefinition::configSource)).containsExactly(ConfigSource.CLAUDE_CODE,
				ConfigSource.YUEMO);
	}

	@DisplayName("全关（含 null）：跳过全部外部目录，仅加载 yuemo 项目规则")
	@Test
	void should_skip_external_rules_when_all_switches_disabled() throws IOException {
		write(cwd.resolve(".trae/rules/trae-a.md"), "# trae a");
		write(cwd.resolve(".claude/rules/claude-a.md"), "# claude a");
		write(cwd.resolve(".yuemoagent/rules/own.md"), "# own");

		// null 字段一律视为关闭（yml 默认全关语义）
		List<RuleDefinition> rules = projectRules(newLoader(null, null, null));

		assertThat(rules).hasSize(1);
		assertThat(rules.get(0).name()).isEqualTo("own");
		assertThat(rules.get(0).configSource()).isEqualTo(ConfigSource.YUEMO);
	}

	@DisplayName("frontmatter 按工具区分：Trae 读 globs，Claude Code 读 paths")
	@Test
	void should_strip_frontmatter_with_tool_specific_match_field() throws IOException {
		String traeRule = "---\ndescription: Vue 组件规范\nglobs: \"**/*.vue\"\n---\n\n# Vue 正文";
		String claudeRule = "---\ndescription: Python 规范\npaths: \"**/*.py\"\n---\n\n# Python 正文";
		write(cwd.resolve(".trae/rules/vue.md"), traeRule);
		write(cwd.resolve(".claude/rules/python.md"), claudeRule);

		List<RuleDefinition> rules = projectRules(newLoader(true, true, null));

		assertThat(rules).hasSize(2);
		String traeContent = rules.get(0).content();
		assertThat(traeContent).startsWith("<!-- 来源：Trae | 适用条件：描述=Vue 组件规范；匹配=**/*.vue -->");
		assertThat(traeContent).endsWith("# Vue 正文");
		String claudeContent = rules.get(1).content();
		assertThat(claudeContent).startsWith("<!-- 来源：Claude Code | 适用条件：描述=Python 规范；匹配=**/*.py -->");
		assertThat(claudeContent).endsWith("# Python 正文");
	}

	@DisplayName("无 frontmatter：纯 markdown 降级原样加载")
	@Test
	void should_keep_pure_markdown_when_no_frontmatter() throws IOException {
		write(cwd.resolve(".claude/rules/plain.md"), "# 纯 markdown 规则");

		List<RuleDefinition> rules = projectRules(newLoader(false, true, null));

		assertThat(rules).hasSize(1);
		assertThat(rules.get(0).content()).isEqualTo("# 纯 markdown 规则");
	}

}
