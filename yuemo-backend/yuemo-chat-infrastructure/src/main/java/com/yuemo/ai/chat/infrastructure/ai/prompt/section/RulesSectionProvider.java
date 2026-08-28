package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.RuleFileProvider;

import org.springframework.stereotype.Component;

/**
 * 项目规则文件段落提供者（实现 {@link PromptSectionProvider}，USER 通道，独立于 Yuemo.md）。
 * <p>
 * 由原 {@code YuemoMdSectionProvider}（rules + Yuemo.md 合并）拆出，只负责 rules 目录规则
 * （{@code .yuemoagent/rules/*.md} + 外部兼容规则 {@code .trae/rules}、{@code .claude/rules}）的拼装。
 * 与 {@code YuemoMdSectionProvider} 各自产出独立段落，由 {@link SectionKey#RULES}（order=50）与
 * {@link SectionKey#YUEMO_MD}（order=60）保证 rules 排在 Yuemo.md 之前。
 * </p>
 * <p>
 * <b>多文件拼接与来源内联</b>：所有生效规则拼接进同一条 text，每个规则以 {@code - {文件路径}\n{内容}} 块标注来源，
 * 不再依赖 {@code PromptSection.source} 字段。结构对齐 trea.json 的 {@code <rules>} 块。
 * </p>
 * <p>
 * <b>外部软件兼容</b>：受兼容开关加载的外部规则（Trae/Claude Code/Codex）由 {@link RuleFileProvider} 混入返回，
 * 本 Provider 按来源排序，把 yuemo 自有规则排在前、外部规则追加在后，保证拼接顺序稳定。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["provide(ctx)"] --> B["ruleFileProvider.listRules(workspace)"]
 *     B --> C["过滤空内容"]
 *     C --> D["按来源排序(sourcePriority): YUEMO 在前, TRAE/CLAUDE_CODE/CODEX 在后"]
 *     D --> E{"为空?"}
 *     E -->|是| F["返回空列表"]
 *     E -->|否| G["逐规则拼 '- 路径\\n内容', 以 \\n\\n 连接"]
 *     G --> H["包进 <rules><always_applied_workspace_rules>...</rules>"]
 *     H --> I["返回 [PromptSection(RULES, text, USER)]"]
 * ```
 * @formatter:on
 */
@Component
public class RulesSectionProvider implements PromptSectionProvider {

	/** <rules> 块起始标签（对齐 trea.json 结构） */
	private static final String RULES_BLOCK_OPEN = "<rules>\n<always_applied_workspace_rules description=\"项目级规则文件\">\n";

	/** <rules> 块结束标签 */
	private static final String RULES_BLOCK_CLOSE = "</always_applied_workspace_rules>\n\n</rules>";

	private final RuleFileProvider ruleFileProvider;

	public RulesSectionProvider(RuleFileProvider ruleFileProvider) {
		this.ruleFileProvider = ruleFileProvider;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.RULES;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		List<RuleDefinition> rules = ruleFileProvider.listRules(ctx.workspace())
			.stream()
			.filter(r -> r.content() != null && !r.content().isBlank())
			.sorted(Comparator.comparingInt(r -> sourcePriority(r.configSource())))
			.toList();
		if (rules.isEmpty()) {
			return List.of();
		}
		String body = rules.stream().map(this::formatBlock).collect(Collectors.joining("\n\n"));
		String text = RULES_BLOCK_OPEN + body + "\n" + RULES_BLOCK_CLOSE;
		return List.of(new PromptSection(UserSectionKey.RULES, text));
	}

	/**
	 * 拼装单个规则为「路径标注 + 内容」块。
	 * @param rule 规则定义（外部规则内容已含「适用条件」头注）
	 * @return {@code "- {location}\n{content}"}
	 */
	private String formatBlock(RuleDefinition rule) {
		return "- " + rule.location() + "\n" + rule.content();
	}

	/**
	 * 来源排序权重：yuemo 自有规则在前，外部兼容规则按工具顺序追加在后。
	 * @param source 来源工具标识
	 * @return 排序权重（数值小排前）
	 */
	private int sourcePriority(ConfigSource source) {
		return switch (source) {
			case YUEMO -> 0;
			case TRAE -> 1;
			case CLAUDE_CODE -> 2;
			case CODEX -> 3;
		};
	}

}