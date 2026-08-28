package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.PromptChannel;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;

/**
 * {@link RulesSectionProvider} 与 {@link YuemoMdSectionProvider} 多文件拼接与来源排序单元测试。
 * <p>
 * 覆盖拆分后的两个独立 Provider 的核心行为：
 * </p>
 * <ul>
 * <li>rules 段 key 为 {@link SectionKey#RULES}、Yuemo.md 段 key 为
 * {@link SectionKey#YUEMO_MD}，均 USER 通道。</li>
 * <li>多文件拼接进同一条 text，每文件以 {@code - {路径}\n{内容}} 标注来源（不依赖 source 字段）。</li>
 * <li>来源排序：yuemo 自有在前，外部（Trae/Claude Code/Codex）追加在后，即使 Loader 返回乱序也稳定重排。</li>
 * <li>rules 段以 {@code <rules>} 包裹；Yuemo.md 段以引导指令开头。</li>
 * </ul>
 */
class RulesAndYuemoMdSectionProviderTest {

	private final SystemPromptContext ctx = new SystemPromptContext(Workspace.create("测试工作区", Path.of(".")), null,
			SystemPromptContext.MAIN_SESSION_DEPTH, ToolMode.ALL, Set.of());

	/** 构造返回乱序规则列表的假 {@link RuleFileProvider}（验证 Provider 内部按来源重排） */
	private RuleFileProvider rulesInScrambledOrder(Iterable<RuleDefinition> defs) {
		List<RuleDefinition> listed = List.copyOf(toList(defs));
		return new RuleFileProvider() {
			@Override
			public List<RuleDefinition> listRules(Workspace workspace) {
				return listed;
			}

			@Override
			public void reload() {
			}
		};
	}

	/** 构造返回乱序 Yuemo.md 列表的假 {@link YuemoMdProvider} */
	private YuemoMdProvider yuemoMdInScrambledOrder(Iterable<YuemoMdDefinition> defs) {
		List<YuemoMdDefinition> listed = List.copyOf(toList(defs));
		return new YuemoMdProvider() {
			@Override
			public List<YuemoMdDefinition> listYuemoMd(Workspace workspace) {
				return listed;
			}

			@Override
			public void reload() {
			}
		};
	}

	@Test
	void rules空集时不产出段落() {
		RulesSectionProvider provider = new RulesSectionProvider(rulesInScrambledOrder(List.of()));
		assertThat(provider.provide(ctx)).isEmpty();
	}

	@Test
	void rules按来源重排且路径内联并以rules标签包裹() {
		Path traePath = Path.of("c:/w/.trae/rules/trae.md");
		Path claudePath = Path.of("c:/w/.claude/rules/claude.md");
		Path yuemoPath = Path.of("c:/w/.yuemoagent/rules/coding.md");
		RuleDefinition trae = RuleDefinition.of(ResourceScope.PROJECT, "trae", "# trae 规则", ConfigSource.TRAE,
				traePath);
		RuleDefinition claude = RuleDefinition.of(ResourceScope.PROJECT, "claude", "# claude 规则",
				ConfigSource.CLAUDE_CODE, claudePath);
		RuleDefinition yuemo = RuleDefinition.of(ResourceScope.PROJECT, "coding", "# coding 规则", ConfigSource.YUEMO,
				yuemoPath);
		RulesSectionProvider provider = new RulesSectionProvider(rulesInScrambledOrder(List.of(trae, yuemo, claude)));

		List<PromptSection> sections = provider.provide(ctx);
		assertThat(sections).hasSize(1);
		PromptSection section = sections.get(0);
		assertThat(section.key()).isEqualTo(UserSectionKey.RULES);
		assertThat(section.channel()).isEqualTo(PromptChannel.USER);

		String text = section.text();
		// 单段拼接，标签包裹
		assertThat(text).startsWith("<rules>\n<always_applied_workspace_rules").endsWith("</rules>");
		// 路径内联（不依赖 source 字段）——按 Path.toString() 平台分隔符断言
		assertThat(text).contains("- " + yuemoPath + "\n# coding 规则");
		assertThat(text).contains("- " + traePath + "\n# trae 规则");
		assertThat(text).contains("- " + claudePath + "\n# claude 规则");
		// 来源重排：yuemo 在前，外部追加在后（即便入参乱序）
		assertThat(text.indexOf(yuemoPath.toString())).isLessThan(text.indexOf(traePath.toString()))
			.isLessThan(text.indexOf(claudePath.toString()));
	}

	@Test
	void yuemoMd空集时不产出段落() {
		YuemoMdSectionProvider provider = new YuemoMdSectionProvider(yuemoMdInScrambledOrder(List.of()));
		assertThat(provider.provide(ctx)).isEmpty();
	}

	@Test
	void yuemoMd拼接引导指令与路径内联块并按来源重排() {
		Path claudePath = Path.of("c:/w/CLAUDE.md");
		Path yuemoPath = Path.of("c:/w/Yuemo.md");
		YuemoMdDefinition claude = YuemoMdDefinition.of(ResourceScope.PROJECT, "# claude 指令", ConfigSource.CLAUDE_CODE,
				claudePath);
		YuemoMdDefinition yuemo = YuemoMdDefinition.of(ResourceScope.PROJECT, "# yuemo 指令", ConfigSource.YUEMO,
				yuemoPath);
		YuemoMdSectionProvider provider = new YuemoMdSectionProvider(yuemoMdInScrambledOrder(List.of(claude, yuemo)));

		List<PromptSection> sections = provider.provide(ctx);
		assertThat(sections).hasSize(1);
		PromptSection section = sections.get(0);
		assertThat(section.key()).isEqualTo(UserSectionKey.YUEMO_MD);
		assertThat(section.channel()).isEqualTo(PromptChannel.USER);

		String text = section.text();
		// 引导指令开头
		assertThat(text).startsWith("Yuemo.md 用户指令如下所示");
		// 路径内联（按 Path.toString() 平台分隔符断言）
		assertThat(text).contains("- " + yuemoPath + "\n# yuemo 指令");
		assertThat(text).contains("- " + claudePath + "\n# claude 指令");
		// 来源重排：yuemo 在前，外部追加在后
		assertThat(text.indexOf(yuemoPath.toString())).isLessThan(text.indexOf(claudePath.toString()));
	}

	/** 将可迭代的规则/指令定义转为列表（支持直接传 List） */
	private <T> List<T> toList(Iterable<T> defs) {
		List<T> result = new ArrayList<>();
		defs.forEach(result::add);
		return result;
	}

}