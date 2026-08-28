package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * {@link HiddenToolsSectionProvider} 隐藏工具段渲染逻辑单元测试。
 * <p>
 * 覆盖三块核心渲染行为：
 * </p>
 * <ul>
 * <li>隐藏工具名集合为空时不产出段落（返回空列表）。</li>
 * <li>非空集合渲染「- 工具名」纯名列表，按工具名字典序排序（跨 turn / 跨 session 输出稳定）。</li>
 * <li>段落文本包含简短工作流说明（SearchExtraTools 发现 + ExecuteExtraTool 执行）与「可用隐藏工具」标题。</li>
 * <li>SEARCH 模式：同样列出纯工具名列表（锚定搜索目标），但工作流引导改为 SearchTools 装载，且不出现两步中转元工具。</li>
 * </ul>
 */
class HiddenToolsSectionProviderTest {

	private final HiddenToolsSectionProvider provider = new HiddenToolsSectionProvider();

	private SystemPromptContext ctx(Set<String> deferred) {
		Workspace workspace = Workspace.create("测试工作区", Path.of("."));
		return new SystemPromptContext(workspace, null, SystemPromptContext.MAIN_SESSION_DEPTH, ToolMode.HIDDEN,
				deferred);
	}

	/** SEARCH 模式上下文（复用同一 deferred 集合，验证按模式分流渲染） */
	private SystemPromptContext searchCtx(Set<String> deferred) {
		Workspace workspace = Workspace.create("测试工作区", Path.of("."));
		return new SystemPromptContext(workspace, null, SystemPromptContext.MAIN_SESSION_DEPTH, ToolMode.SEARCH,
				deferred);
	}

	@Test
	void 隐藏工具集合为空时不产出段落() {
		List<PromptSection> sections = provider.provide(ctx(Set.of()));
		assertThat(sections).isEmpty();
	}

	@Test
	void 渲染纯工具名列表且按字典序排序() {
		Set<String> deferred = Set.of("Bash", "WebSearch", "Read");
		List<PromptSection> sections = provider.provide(ctx(deferred));

		assertThat(sections).hasSize(1);
		String text = sections.get(0).text();
		// 字典序：Bash < Read < WebSearch；仅列名，不附描述
		assertThat(text).contains("- Bash").contains("- Read").contains("- WebSearch");
		assertThat(text.indexOf("- Bash")).isLessThan(text.indexOf("- Read"));
		assertThat(text.indexOf("- Read")).isLessThan(text.indexOf("- WebSearch"));
	}

	@Test
	void 段落文本包含两步工作流说明与列表标题() {
		List<PromptSection> sections = provider.provide(ctx(Set.of("Bash")));

		assertThat(sections).hasSize(1);
		String text = sections.get(0).text();
		assertThat(text).contains("# 隐藏工具（延迟加载）");
		assertThat(text).contains("可用隐藏工具");
		assertThat(text).contains("SearchExtraTools");
		assertThat(text).contains("ExecuteExtraTool");
	}

	@Test
	void 段落标识为HIDDEN_TOOLS() {
		List<PromptSection> sections = provider.provide(ctx(Set.of("Bash")));
		assertThat(sections).hasSize(1);
		assertThat(sections.get(0).key()).isEqualTo(SystemSectionKey.HIDDEN_TOOLS);
	}

	@Test
	void SEARCH模式暴露纯工具名列表并引导装载() {
		List<PromptSection> sections = provider.provide(searchCtx(Set.of("Bash", "WebSearch")));

		assertThat(sections).hasSize(1);
		String text = sections.get(0).text();
		// 与 HIDDEN 一样列出纯工具名，让 LLM 锚定 SearchTools 的搜索目标
		assertThat(text).contains("- Bash");
		assertThat(text).contains("- WebSearch");
		assertThat(text).contains("可用隐藏工具");
		// 引导用 SearchTools 装载；区分于 HIDDEN：不出现两步中转元工具
		assertThat(text).contains("SearchTools");
		assertThat(text).contains("装载");
		assertThat(text).doesNotContain("SearchExtraTools");
		assertThat(text).doesNotContain("ExecuteExtraTool");
	}

	@Test
	void SEARCH模式含装载查询语法() {
		List<PromptSection> sections = provider.provide(searchCtx(Set.of("Bash")));

		assertThat(sections).hasSize(1);
		String text = sections.get(0).text();
		assertThat(text).contains("select:");
		// 查询语法语义为「装载」而非「执行」
		assertThat(text).contains("精确装载");
	}

}