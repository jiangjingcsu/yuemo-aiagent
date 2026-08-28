package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.infrastructure.ai.mcp.McpSkillLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * {@link YuemoSkillRegistryAdapter} 中 MCP Skill 合并行为的单元测试（Task 10.2）。
 *
 * <p>
 * 验证 {@link YuemoSkillRegistryAdapter#mergedView(Path)} 的合并优先级： MCP Skills →
 * 全局快照（内置+用户级）→ 项目级，后 put 覆盖前 put，本地 Skill 可覆盖同名 MCP Skill。
 * </p>
 *
 * <p>
 * <b>测试策略</b>：不启动 Spring，直接 new {@link YuemoSkillRegistryAdapter} + mock
 * {@link SkillScanner} + mock {@link McpSkillLoader}。覆盖范围：
 * </p>
 * <ul>
 * <li>MCP Skill 与本地 Skill 同名时被本地（项目级/全局/内置）覆盖</li>
 * <li>MCP Skill 与本地 Skill 不同名时全部保留</li>
 * <li>空 MCP / 空本地边界场景</li>
 * <li>{@code reload()} 后 MCP Skills 仍能正常合并（MCP 来源动态、不参与 reload）</li>
 * <li>{@code workspace=null} 时仅返回全局 + MCP（不加载项目级）</li>
 * <li>{@code size}/{@code contains} 行为包含 MCP Skills 计数</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("YuemoSkillRegistryAdapter: MCP Skill 合并优先级（Task 10.2）")
class YuemoSkillRegistryAdapterMcpMergeTest {

	@Mock
	private SkillScanner scanner;

	@Mock
	private McpSkillLoader mcpSkillLoader;

	/** 测试用 cwd（绝对路径，避免 Windows/Unix 路径差异影响 stub 匹配） */
	private Path cwd;

	private Workspace workspace;

	@BeforeEach
	void setUp() {
		cwd = Path.of("/tmp/yuemo-skill-merge-test").toAbsolutePath().normalize();
		workspace = Workspace.create("test-ws", cwd);
		// 默认 stub：构造时 loadGlobal 调 loadUser + loadBuiltin 返回空列表
		when(scanner.loadUser()).thenReturn(List.of());
		when(scanner.loadBuiltin()).thenReturn(List.of());
	}

	/** 构造一个本地 Skill（用于 mock scanner 返回值） */
	private static SkillDefinition localSkill(String name, String desc, ResourceScope source) {
		return SkillDefinition.of(name, desc, null, source, ConfigSource.YUEMO, List.of(), List.of(), "正文-" + name);
	}

	/** 构造一个 MCP Skill（source=EMBEDDED，与 McpSkillLoader 实际产出一致） */
	private static SkillDefinition mcpSkill(String name, String desc) {
		return SkillDefinition.of(name, desc, null, ResourceScope.EMBEDDED, ConfigSource.YUEMO, List.of(), List.of(),
				"MCP 正文-" + name);
	}

	@Nested
	@DisplayName("MCP Skill 合并优先级")
	class MergePriorityTest {

		@Test
		@DisplayName("MCP Skills 与本地 Skills 不同名时全部保留")
		void shouldKeepAllWhenNamesDiffer() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("builtin", "内置 Skill", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of(localSkill("proj", "项目 Skill", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__github__pr", "MCP 创建 PR 指引")));

			List<SkillDefinition> all = adapter.listAll(workspace);

			assertThat(all).hasSize(3);
			assertThat(all).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("builtin", "proj", "mcp__github__pr");
		}

		@Test
		@DisplayName("全局级 Skill 覆盖同名 MCP Skill")
		void globalShouldOverrideMcp() {
			when(scanner.loadUser()).thenReturn(List.of(localSkill("search", "全局级搜索 Skill", ResourceScope.GLOBAL)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("search", "MCP 搜索 Skill")));

			Optional<SkillDefinition> found = adapter.findByName("search", workspace);

			assertThat(found).isPresent();
			assertThat(found.get().description()).isEqualTo("全局级搜索 Skill");
			assertThat(found.get().source()).isEqualTo(ResourceScope.GLOBAL);
		}

		@Test
		@DisplayName("项目级 Skill 覆盖同名 MCP Skill")
		void projectShouldOverrideMcp() {
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd))
				.thenReturn(List.of(localSkill("search", "项目级搜索 Skill", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("search", "MCP 搜索 Skill")));

			Optional<SkillDefinition> found = adapter.findByName("search", workspace);

			assertThat(found).isPresent();
			assertThat(found.get().description()).isEqualTo("项目级搜索 Skill");
			assertThat(found.get().source()).isEqualTo(ResourceScope.PROJECT);
		}

		@Test
		@DisplayName("项目级 Skill 覆盖同名 内置 与 MCP Skill（三级优先级：MCP < 内置 < 全局 < 项目级）")
		void projectShouldOverrideBuiltinAndMcp() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("search", "内置搜索 Skill", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd))
				.thenReturn(List.of(localSkill("search", "项目级搜索 Skill", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("search", "MCP 搜索 Skill")));

			Optional<SkillDefinition> found = adapter.findByName("search", workspace);

			assertThat(found).isPresent();
			assertThat(found.get().description()).isEqualTo("项目级搜索 Skill");
			assertThat(found.get().source()).isEqualTo(ResourceScope.PROJECT);
		}

		@Test
		@DisplayName("workspace=null 时仅返回 全局快照 + MCP Skills（不加载项目级）")
		void shouldReturnGlobalAndMcpWhenWorkspaceNull() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("builtin", "内置 Skill", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__server__skill", "MCP Skill")));

			// workspace=null：项目级不加载，仅合并 全局 + MCP
			List<SkillDefinition> all = adapter.listAll(null);

			assertThat(all).hasSize(2);
			assertThat(all).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("builtin", "mcp__server__skill");
			// findByName 命中 MCP Skill
			Optional<SkillDefinition> found = adapter.findByName("mcp__server__skill", null);
			assertThat(found).isPresent();
			assertThat(found.get().description()).isEqualTo("MCP Skill");
		}

	}

	@Nested
	@DisplayName("空 MCP / 空本地 Skills 边界")
	class EmptyBoundaryTest {

		@Test
		@DisplayName("McpSkillLoader.listAll 返回空时 mergedView 只含本地 Skills")
		void shouldReturnOnlyLocalWhenMcpEmpty() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("builtin", "内置 Skill", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of(localSkill("proj", "项目级 Skill", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll()).thenReturn(List.of());

			List<SkillDefinition> all = adapter.listAll(workspace);

			assertThat(all).hasSize(2);
			assertThat(all).extracting(SkillDefinition::name).containsExactlyInAnyOrder("builtin", "proj");
			assertThat(all).allSatisfy(s -> assertThat(s.name()).doesNotStartWith("mcp__"));
		}

		@Test
		@DisplayName("本地 Skills 为空时 mergedView 只含 MCP Skills")
		void shouldReturnOnlyMcpWhenLocalEmpty() {
			// 构造时 loadUser/loadBuiltin 均返回空，globalSkills 为空
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__github__pr", "MCP 创建 PR 指引")));

			List<SkillDefinition> all = adapter.listAll(workspace);

			assertThat(all).hasSize(1);
			assertThat(all.get(0).name()).isEqualTo("mcp__github__pr");
			assertThat(all.get(0).description()).isEqualTo("MCP 创建 PR 指引");
		}

		@Test
		@DisplayName("MCP Skills 与本地 Skills 全为空时返回空列表")
		void shouldReturnEmptyWhenAllEmpty() {
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of());

			List<SkillDefinition> all = adapter.listAll(workspace);

			assertThat(all).isEmpty();
			assertThat(adapter.size(workspace)).isZero();
		}

	}

	@Nested
	@DisplayName("reload 不影响 MCP Skills 合并")
	class ReloadTest {

		@Test
		@DisplayName("reload 后再次 listAll 仍能合并 MCP Skills（MCP 来源动态、不参与 reload）")
		void shouldStillMergeMcpAfterReload() {
			// 第一次构造：loadUser 返回 [skillA]
			when(scanner.loadUser()).thenReturn(List.of(localSkill("skillA", "全局 Skill A", ResourceScope.GLOBAL)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__github__pr", "MCP 创建 PR 指引")));

			// reload 前：合并视图 = {skillA, mcp__github__pr}
			List<SkillDefinition> before = adapter.listAll(workspace);
			assertThat(before).hasSize(2);
			assertThat(before).extracting(SkillDefinition::name).containsExactlyInAnyOrder("skillA", "mcp__github__pr");

			// reload：loadUser 第二次返回 [skillA, skillB]（模拟新增了用户级 Skill）
			when(scanner.loadUser()).thenReturn(List.of(localSkill("skillA", "全局 Skill A", ResourceScope.GLOBAL),
					localSkill("skillB", "全局 Skill B", ResourceScope.GLOBAL)));
			adapter.reload();

			// reload 后：MCP 来源未受影响，仍能合并
			List<SkillDefinition> after = adapter.listAll(workspace);
			assertThat(after).hasSize(3);
			assertThat(after).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("skillA", "skillB", "mcp__github__pr");
		}

		@Test
		@DisplayName("reload 清空项目级缓存，再次访问重新加载并合并 MCP Skills")
		void shouldReloadProjectCacheAfterReload() {
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			// 第一次访问项目级：loadProject 返回空
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__server__skill", "MCP Skill")));
			assertThat(adapter.listAll(workspace)).hasSize(1);

			// reload 后清空项目级缓存，stub 返回新增 [proj-skill]
			when(scanner.loadProject(cwd))
				.thenReturn(List.of(localSkill("proj-skill", "项目级 Skill", ResourceScope.PROJECT)));
			adapter.reload();

			List<SkillDefinition> after = adapter.listAll(workspace);
			assertThat(after).hasSize(2);
			assertThat(after).extracting(SkillDefinition::name)
				.containsExactlyInAnyOrder("proj-skill", "mcp__server__skill");
		}

	}

	@Nested
	@DisplayName("size / contains 行为")
	class SizeAndContainsTest {

		@Test
		@DisplayName("size 包含 MCP Skills 计数")
		void sizeShouldIncludeMcp() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("builtin", "内置 Skill", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of(localSkill("proj", "项目级 Skill", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll())
				.thenReturn(List.of(mcpSkill("mcp__a__1", "MCP Skill A1"), mcpSkill("mcp__b__2", "MCP Skill B2")));

			// 内置(1) + 项目级(1) + MCP(2) = 4
			assertThat(adapter.size(workspace)).isEqualTo(4);
		}

		@Test
		@DisplayName("contains 命中 MCP Skill 名（同名时被本地覆盖）")
		void containsShouldFindMcp() {
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of());
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__server__skill", "MCP Skill")));

			assertThat(adapter.contains("mcp__server__skill", workspace)).isTrue();
			assertThat(adapter.contains("nonexistent", workspace)).isFalse();
		}

		@Test
		@DisplayName("listAll 按 name 升序排序（含 MCP Skills）")
		void listAllShouldSortByName() {
			when(scanner.loadBuiltin()).thenReturn(List.of(localSkill("zeta", "Z 内置", ResourceScope.EMBEDDED)));
			YuemoSkillRegistryAdapter adapter = new YuemoSkillRegistryAdapter(scanner, mcpSkillLoader);
			when(scanner.loadProject(cwd)).thenReturn(List.of(localSkill("alpha", "A 项目级", ResourceScope.PROJECT)));
			when(mcpSkillLoader.listAll()).thenReturn(List.of(mcpSkill("mcp__github__pr", "MCP PR")));

			List<SkillDefinition> all = adapter.listAll(workspace);

			assertThat(all).extracting(SkillDefinition::name).containsExactly("alpha", "mcp__github__pr", "zeta");
		}

	}

}
