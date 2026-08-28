package com.yuemo.ai.chat.infrastructure.ai.skill;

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
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 外部配置兼容 spec（SkillScanner 扩展）的单元测试。
 *
 * <p>
 * 覆盖范围：
 * </p>
 * <ul>
 * <li>三开关组合：仅 trae 开 → 只扫 .trae/skills；仅 claudeCode 开 → 只扫 .claude/skills；全开 → 全部叠加</li>
 * <li>全关（null 视为关）：仅加载 .yuemoagent/skills</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，@TempDir 构造项目目录 + mock {@link BusinessConfigPort} 控制三开关。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("外部 Skill 兼容加载（SkillScanner）")
class SkillScannerCompatibilityTest {

	@TempDir
	Path cwd;

	@Mock
	private BusinessConfigPort configPort;

	/** 按三开关构造扫描器（trae / claudeCode / codex 独立控制，null 视为 false） */
	private SkillScanner newScanner(Boolean trae, Boolean claudeCode, Boolean codex) {
		ChatSettings.ChatSection chat = new ChatSettings.ChatSection(null, null, null, null, null, null, null, null,
				null, null, null, new ChatSettings.Compatibility(trae, claudeCode, codex), null, null);
		when(configPort.current())
			.thenReturn(new BusinessConfigSnapshot(chat, null, null, null, null, null, List.of()));
		return new SkillScanner(configPort);
	}

	private void writeSkill(Path skillsRoot, String skillName) throws IOException {
		Path skillDir = skillsRoot.resolve(skillName);
		Files.createDirectories(skillDir);
		Files.writeString(skillDir.resolve("SKILL.md"),
				"---\nname: " + skillName + "\ndescription: " + skillName + " 描述\n---\nbody");
	}

	@DisplayName("全开：Trae + Claude Code + yuemo 项目级全部加载，顺序为外部在前 yuemo 项目级在后")
	@Test
	void should_load_all_skill_sources_when_both_switches_enabled() throws IOException {
		writeSkill(cwd.resolve(".trae/skills"), "trae-skill");
		writeSkill(cwd.resolve(".claude/skills"), "claude-skill");
		writeSkill(cwd.resolve(".yuemoagent/skills"), "own-skill");

		List<SkillDefinition> skills = newScanner(true, true, null).loadProject(cwd);

		assertThat(skills).hasSize(3);
		// 外部在前、yuemo 项目级在后：Registry 按放入顺序覆盖同名，yuemo 项目级胜出
		assertThat(skills.stream().map(SkillDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.CLAUDE_CODE, ConfigSource.YUEMO);
		assertThat(skills.stream().map(SkillDefinition::name)).containsExactly("trae-skill", "claude-skill",
				"own-skill");
	}

	@DisplayName("仅开 trae：只扫 .trae/skills，跳过 .claude/skills")
	@Test
	void should_load_only_trae_skills_when_only_trae_enabled() throws IOException {
		writeSkill(cwd.resolve(".trae/skills"), "trae-skill");
		writeSkill(cwd.resolve(".claude/skills"), "claude-skill");
		writeSkill(cwd.resolve(".yuemoagent/skills"), "own-skill");

		List<SkillDefinition> skills = newScanner(true, false, null).loadProject(cwd);

		assertThat(skills).hasSize(2);
		assertThat(skills.stream().map(SkillDefinition::configSource)).containsExactly(ConfigSource.TRAE,
				ConfigSource.YUEMO);
	}

	@DisplayName("仅开 claudeCode：只扫 .claude/skills，跳过 .trae/skills")
	@Test
	void should_load_only_claude_skills_when_only_claude_enabled() throws IOException {
		writeSkill(cwd.resolve(".trae/skills"), "trae-skill");
		writeSkill(cwd.resolve(".claude/skills"), "claude-skill");
		writeSkill(cwd.resolve(".yuemoagent/skills"), "own-skill");

		List<SkillDefinition> skills = newScanner(false, true, null).loadProject(cwd);

		assertThat(skills).hasSize(2);
		assertThat(skills.stream().map(SkillDefinition::configSource)).containsExactly(ConfigSource.CLAUDE_CODE,
				ConfigSource.YUEMO);
	}

	@DisplayName("全关（null 视为关）：跳过外部目录，仅加载 yuemo 项目级 Skill")
	@Test
	void should_skip_external_skills_when_all_switches_disabled() throws IOException {
		writeSkill(cwd.resolve(".trae/skills"), "trae-skill");
		writeSkill(cwd.resolve(".yuemoagent/skills"), "own-skill");

		List<SkillDefinition> skills = newScanner(null, null, null).loadProject(cwd);

		assertThat(skills).hasSize(1);
		assertThat(skills.get(0).configSource()).isEqualTo(ConfigSource.YUEMO);
	}

}
