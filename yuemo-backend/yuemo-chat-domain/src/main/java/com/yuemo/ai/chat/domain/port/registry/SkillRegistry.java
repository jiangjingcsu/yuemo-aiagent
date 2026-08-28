package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Skill 注册中心端口：查询/获取 Skill 元数据与内容。
 * <p>
 * 由 infrastructure 层实现，提供三层加载的 Skill 定义（内置 classpath + 用户级 + 项目级）。 优先级：项目级 &gt; 用户级 &gt;
 * 内置（内置生效优先级最低，可被用户/项目级同名替换）。
 * </p>
 * <p>
 * 采用渐进式披露模式（对齐 opencode 全量缓存）：
 * <ul>
 * <li>listAll/findByName - 返回含正文的 SkillDefinition（加载阶段全量读取正文缓存，进程级不再读盘）</li>
 * <li>search - 带排名的搜索，帮助 LLM 快速定位相关 skill</li>
 * </ul>
 * </p>
 * <p>
 * 用户消息 SKILLS 段的拼装职责由 infrastructure 层的
 * {@code com.yuemo.ai.chat.infrastructure.ai.prompt.section.SkillsSectionProvider} 接管，
 * Registry 仅负责加载/缓存/查询 Skill 元数据，单一职责。
 * </p>
 * <p>
 * 无 Workspace 方法仅返回内置 + 用户级 Skill；带 Workspace 方法额外合并该 Workspace 下的项目级 Skill。
 * </p>
 */
public interface SkillRegistry extends Reloadable {

	/** 获取所有已注册 Skill（内置 + 用户级，不含项目级） */
	default List<SkillDefinition> listAll() {
		return listAll(null);
	}

	/** 获取所有已注册 Skill（带 Workspace，合并项目级 Skill） */
	List<SkillDefinition> listAll(Workspace workspace);

	/** 按名称获取 Skill（内置 + 用户级，不含项目级） */
	default Optional<SkillDefinition> findByName(String name) {
		return findByName(name, null);
	}

	/** 按名称获取 Skill（带 Workspace，合并项目级 Skill） */
	Optional<SkillDefinition> findByName(String name, Workspace workspace);

	/** 判断 Skill 是否存在（内置 + 用户级，不含项目级） */
	default boolean contains(String name) {
		return contains(name, null);
	}

	/** 判断 Skill 是否存在（带 Workspace，合并项目级 Skill） */
	boolean contains(String name, Workspace workspace);

	/** 获取 Skill 数量（带 Workspace，合并项目级 Skill） */
	int size(Workspace workspace);

	/**
	 * 带排名的搜索，帮助 LLM 快速定位相关 skill。
	 * @param query 搜索关键词；为空时返回全部 Skill
	 * @param workspace 工作区聚合根
	 * @return 按匹配度排序的 Skill 列表
	 */
	default List<SkillDefinition> search(String query, Workspace workspace) {
		if (query == null || query.isBlank()) {
			return listAll(workspace);
		}
		String normalized = query.trim().toLowerCase(Locale.ROOT);
		return listAll(workspace).stream().map(skill -> {
			int rank = searchRank(skill, normalized);
			return rank == Integer.MAX_VALUE ? null : new java.util.AbstractMap.SimpleEntry<>(skill, rank);
		})
			.filter(java.util.Objects::nonNull)
			.sorted(java.util.Map.Entry.<SkillDefinition, Integer>comparingByValue()
				.thenComparing(e -> e.getKey().name()))
			.map(java.util.Map.Entry::getKey)
			.toList();
	}

	private int searchRank(SkillDefinition skill, String query) {
		String name = skill.name().toLowerCase(Locale.ROOT);
		String description = skill.description().toLowerCase(Locale.ROOT);
		// EMBEDDED skill 的 skillPath 为 null，路径不参与搜索匹配
		String path = skill.skillPath() != null ? skill.skillPath().toString().toLowerCase(Locale.ROOT) : "";
		if (name.equals(query)) {
			return 0;
		}
		if (name.startsWith(query)) {
			return 1;
		}
		if (name.contains(query)) {
			return 2;
		}
		if (description.contains(query) || path.contains(query)) {
			return 3;
		}
		return Integer.MAX_VALUE;
	}

}
