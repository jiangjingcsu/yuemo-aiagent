package com.yuemo.ai.chat.application.tool;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ToolCategory;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link HiddenToolClassifier#computeFixedToolNames} 单元测试。
 * <p>
 * 固化三模式固定工具集的<b>隔离约束</b>：三个元工具（SearchExtraTools / ExecuteExtraTool / SearchTools）虽在
 * {@code ToolType} 均标记 {@code coreTool=true}，但各自归属特定模式，固定集必须按当前模式<b>显式</b>注入本模式专属元工具， 不得经
 * {@code coreFixed} 把元工具跨模式捞进对方固定集（HIDDEN 不该混入 SearchTools，SEARCH 不该混入两步中转元工具）。 同时覆盖：ALL
 * 模式排除全部元工具、元工具被白名单排除时的模式退化（回落全量注入）、MCP alwaysLoad 记入核心集。
 * </p>
 */
@DisplayName("HiddenToolClassifier.computeFixedToolNames 三模式隔离")
class HiddenToolClassifierTest {

	/** 核心内置工具（coreTool=true，非元工具） */
	private static final String READ = ToolType.FILE_READ.toolName();

	private static final String BASH = ToolType.BASH.toolName();

	private static final String SKILL = ToolType.SKILL.toolName();

	/** 非核心内置工具（coreTool=false） */
	private static final String WEB_SEARCH = ToolType.WEB_SEARCH.toolName();

	private static final String WORKFLOW = ToolType.WORKFLOW.toolName();

	/** 两步中转元工具（隐藏模式专属） */
	private static final String SEARCH_EXTRA = ToolType.SEARCH_EXTRA_TOOLS.toolName();

	private static final String EXECUTE_EXTRA = ToolType.EXECUTE_EXTRA_TOOL.toolName();

	/** 动态装载元工具（搜索模式专属） */
	private static final String SEARCH_TOOLS = ToolType.SEARCH_TOOLS.toolName();

	/** MCP 工具：github 声明 alwaysLoad=true，slack 未声明（默认隐藏） */
	private static final String MCP_ALWAYS = "mcp__github";

	private static final String MCP_DEFERRED = "mcp__slack";

	/** 全部允许的工具名集合（模拟默认主 LLM 白名单放行全部注册工具） */
	private static final Set<String> ALL_ALLOWED = Set.of(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, SEARCH_EXTRA,
			EXECUTE_EXTRA, SEARCH_TOOLS, MCP_ALWAYS, MCP_DEFERRED);

	@Test
	@DisplayName("ALL 模式：排除全部元工具，非核心与 MCP 工具全量注入")
	void shouldExcludeAllMetaToolsInAllMode() {
		Set<String> fixed = HiddenToolClassifier.computeFixedToolNames(ToolMode.ALL, ALL_ALLOWED, registry());

		assertThat(fixed).contains(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, MCP_ALWAYS, MCP_DEFERRED);
		assertThat(fixed).doesNotContain(SEARCH_EXTRA, EXECUTE_EXTRA, SEARCH_TOOLS);
	}

	@Test
	@DisplayName("HIDDEN 模式：仅注入两步中转元工具，不得混入 SearchTools")
	void shouldNotLeakSearchToolsIntoHiddenMode() {
		Set<String> fixed = HiddenToolClassifier.computeFixedToolNames(ToolMode.HIDDEN, ALL_ALLOWED, registry());

		// 核心工具 + MCP alwaysLoad + 两步中转元工具
		assertThat(fixed).contains(READ, BASH, SKILL, MCP_ALWAYS, SEARCH_EXTRA, EXECUTE_EXTRA);
		// 回归：SearchTools 是搜索模式专属，不得进入隐藏模式固定集
		assertThat(fixed).doesNotContain(SEARCH_TOOLS);
		// 非核心工具与未声明 alwaysLoad 的 MCP 工具不进入固定集
		assertThat(fixed).doesNotContain(WEB_SEARCH, WORKFLOW, MCP_DEFERRED);
	}

	@Test
	@DisplayName("SEARCH 模式：仅注入 SearchTools，不得混入两步中转元工具")
	void shouldNotLeakRelayMetaToolsIntoSearchMode() {
		Set<String> fixed = HiddenToolClassifier.computeFixedToolNames(ToolMode.SEARCH, ALL_ALLOWED, registry());

		// 核心工具 + MCP alwaysLoad + SearchTools
		assertThat(fixed).contains(READ, BASH, SKILL, MCP_ALWAYS, SEARCH_TOOLS);
		// 回归：两步中转元工具是隐藏模式专属，不得进入搜索模式固定集
		assertThat(fixed).doesNotContain(SEARCH_EXTRA, EXECUTE_EXTRA);
		// 非核心工具与未声明 alwaysLoad 的 MCP 工具不进入固定集
		assertThat(fixed).doesNotContain(WEB_SEARCH, WORKFLOW, MCP_DEFERRED);
	}

	@Test
	@DisplayName("HIDDEN 模式退化：两步中转元工具被白名单排除时回落全量注入")
	void shouldDegradeToAllWhenRelayMetaToolsWhitelistedOut() {
		// 白名单排除 SearchExtraTools + ExecuteExtraTool → 隐藏模式不生效，回落全量
		Set<String> allowed = Set.of(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, SEARCH_TOOLS, MCP_ALWAYS, MCP_DEFERRED);

		Set<String> fixed = HiddenToolClassifier.computeFixedToolNames(ToolMode.HIDDEN, allowed, registry());

		// 全量注入允许的非元工具（含非核心），元工具全部排除（含 SearchTools）
		assertThat(fixed).contains(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, MCP_ALWAYS, MCP_DEFERRED);
		assertThat(fixed).doesNotContain(SEARCH_EXTRA, EXECUTE_EXTRA, SEARCH_TOOLS);
	}

	@Test
	@DisplayName("SEARCH 模式退化：SearchTools 被白名单排除时回落全量注入")
	void shouldDegradeToAllWhenSearchToolsWhitelistedOut() {
		// 白名单排除 SearchTools → 搜索模式不生效，回落全量
		Set<String> allowed = Set.of(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, SEARCH_EXTRA, EXECUTE_EXTRA, MCP_ALWAYS,
				MCP_DEFERRED);

		Set<String> fixed = HiddenToolClassifier.computeFixedToolNames(ToolMode.SEARCH, allowed, registry());

		// 全量注入允许的非元工具，元工具全部排除（含两步中转元工具）
		assertThat(fixed).contains(READ, BASH, SKILL, WEB_SEARCH, WORKFLOW, MCP_ALWAYS, MCP_DEFERRED);
		assertThat(fixed).doesNotContain(SEARCH_EXTRA, EXECUTE_EXTRA, SEARCH_TOOLS);
	}

	/** 构造 ToolRegistry 桩：仅 MCP_ALWAYS 声明 alwaysLoad=true，其余默认 false */
	private static ToolRegistry registry() {
		return new ToolRegistry() {
			@Override
			public Set<String> allToolNames() {
				return ALL_ALLOWED;
			}

			@Override
			public Optional<ToolCategory> categoryOf(String toolName) {
				return Optional.empty();
			}

			@Override
			public boolean isAlwaysLoad(String toolName) {
				return MCP_ALWAYS.equals(toolName);
			}

			@Override
			public void reload() {
				// 桩无需刷新
			}
		};
	}

}