package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import java.util.List;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.enums.SectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.port.gateway.PromptSectionProvider;
import com.yuemo.ai.chat.domain.port.registry.SkillRegistry;

import org.springframework.stereotype.Component;

/**
 * Skill 列表段拼装器（SKILLS）。
 * <p>
 * 全场景产出（主/子 Agent 都可使用 Skill，对齐 opencode sys.skills + instruction.system）。 通过
 * {@link SkillRegistry} 按 cwd 列出全部 Skill，以 markdown 列表形式注入提示词，引导语使用中文（项目规范）。
 * </p>
 * <p>
 * 拼装逻辑迁移自 {@code YuemoSkillRegistryAdapter.getSystemPromptSection(Path)}——拼装职责从 Registry
 * 抽离， 让 Registry 仅负责加载/缓存/查询 Skill 元数据，单一职责。
 * </p>
 * <p>
 * 属 USER 通道（{@link UserSectionKey#SKILLS}）：Skill 名单运行中可 reload 增删（多变内容），并入用户消息 而非系统提示词，避免
 * Skill 变更导致 system 前缀重建。按 {@link SectionOrders#SKILLS}（500） 顺序与
 * rules/Yuemo.md/环境合并为同一条用户消息（位于 rules/Yuemo.md 之后、环境之前）。
 * </p>
 */
@Component
public class SkillsSectionProvider implements PromptSectionProvider {

	/** 段落 markdown 顶级标题（标题 + 空行 + 引导语；对齐 PromptSectionProvider 格式规范） */
	private static final String SKILLS_HEADER = "# 可用 Skill\n\n你可以通过 Skill 工具调用以下 Skill：\n";

	private final SkillRegistry skillRegistry;

	public SkillsSectionProvider(SkillRegistry skillRegistry) {
		this.skillRegistry = skillRegistry;
	}

	@Override
	public SectionKey sectionKey() {
		return UserSectionKey.SKILLS;
	}

	@Override
	public List<PromptSection> provide(SystemPromptContext ctx) {
		List<SkillDefinition> skills = skillRegistry.listAll(ctx.workspace());
		if (skills.isEmpty()) {
			return List.of();
		}

		String list = skills.stream()
			.map(s -> "- " + s.name() + ": " + s.description())
			.collect(Collectors.joining("\n"));
		// 结尾不带 \n，让上层 \n\n join 自然分隔
		return List.of(new PromptSection(UserSectionKey.SKILLS, SKILLS_HEADER + list));
	}

}
