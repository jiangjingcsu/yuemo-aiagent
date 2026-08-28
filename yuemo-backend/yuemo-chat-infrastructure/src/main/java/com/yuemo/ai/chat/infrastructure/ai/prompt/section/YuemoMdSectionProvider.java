package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.gateway.YuemoMdProvider;

import org.springframework.stereotype.Component;

/**
 * Yuemo.md 项目根指令段落提供者（实现 {@link PromptSectionProvider}，USER 通道）。
 * <p>
 * 由原 {@code YuemoMdSectionProvider}（rules + Yuemo.md 合并）拆出，只负责 Yuemo.md 及其外部兼容根指令
 * （{@code CLAUDE.md}/{@code AGENTS.md}）的拼装。与 {@code RulesSectionProvider} 各自产出独立段落，
 * 由 {@link SectionKey#RULES}（order=50）与 {@link SectionKey#YUEMO_MD}（order=60）保证 rules 排在 Yuemo.md 之前。
 *</p>
 * <p>
 * <b>多文件拼接与来源内联</b>：所有生效根指令拼接进同一条 text，每个文件以 {@code - {文件路径}\n{内容}} 块标注来源，
 * 整段以引导指令（对齐 Claude Code 加载 CLAUDE.md 时的引导语）开头，不再依赖 {@code PromptSection.source} 字段。
 * </p>
 * <p>
 * <b>外部软件兼容</b>：受兼容开关加载的外部根指令（Claude Code 的 CLAUDE.md、Codex 的 AGENTS.md）由
 * {@link YuemoMdProvider} 混入返回，本 Provider 按来源排序，把 yuemo 自有指令排在前、外部指令追加在后，保证顺序稳定。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["provide(ctx)"] --> B["yuemoMdProvider.listYuemoMd(workspace)"]
 *     B --> C["过滤空内容"]
 *     C --> D["按来源排序(sourcePriority): YUEMO 在前, CLAUDE_CODE/CODEX 在后"]
 *     D --> E{"为空?"}
 *     E -->|是| F["返回空列表"]
 *     E -->|否| G["逐文件拼 '- 路径\\n内容', 以 \\n\\n 连接"]
 *     G --> H["引导指令 + body 拼为整段 text"]
 *     H --> I["返回 [PromptSection(YUEMO_MD, text, USER)]"]
 * ```
 * @formatter:on
 */
@Component
public class YuemoMdSectionProvider implements PromptSectionProvider {

	/**
	 * 引导指令（Yuemo 风格，对齐 Claude Code 加载 CLAUDE.md 时发给 LLM 的引导语），位于整段头部。
	 */
	private static final String YUEMO_MD_DIRECTIVE = "Yuemo.md 用户指令如下所示。请务必遵守这些指令。重要提示：这些指令将覆盖任何默认行为，你必须严格按照其原文执行。\n\n";

	private final YuemoMdProvider yuemoMdProvider;

	public YuemoMdSectionProvider(YuemoMdProvider yuemoMdProvider) {
		this.yuemoMdProvider = yuemoMdProvider;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.YUEMO_MD;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		List<YuemoMdDefinition> mds = yuemoMdProvider.listYuemoMd(ctx.workspace())
			.stream()
			.filter(m -> !m.content().isBlank())
			.sorted(Comparator.comparingInt(m -> sourcePriority(m.configSource())))
			.toList();
		if (mds.isEmpty()) {
			return List.of();
		}
		String body = mds.stream().map(this::formatBlock).collect(Collectors.joining("\n\n"));
		String text = YUEMO_MD_DIRECTIVE + body;
		return List.of(new PromptSection(UserSectionKey.YUEMO_MD, text));
	}

	/**
	 * 拼装单个根指令文件为「路径标注 + 内容」块。
	 * @param md 根指令定义
	 * @return {@code "- {location}\n{content}"}
	 */
	private String formatBlock(YuemoMdDefinition md) {
		return "- " + md.location() + "\n" + md.content();
	}

	/**
	 * 来源排序权重：yuemo 自有指令在前，外部兼容指令追加在后。
	 * @param source 来源工具标识
	 * @return 排序权重（数值小排前）
	 */
	private int sourcePriority(ConfigSource source) {
		return switch (source) {
			case YUEMO -> 0;
			case CLAUDE_CODE -> 1;
			case CODEX -> 2;
			case TRAE -> 3;
		};
	}

}