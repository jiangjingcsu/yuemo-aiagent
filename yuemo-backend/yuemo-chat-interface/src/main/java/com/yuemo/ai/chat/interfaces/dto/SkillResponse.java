package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;

/**
 * Skill 列表响应 DTO。
 *
 * @param skills Skill 信息列表
 */
public record SkillResponse(List<SkillInfo> skills) {

	/**
	 * 从 SkillDefinition 列表转换。
	 * @param skills Skill 定义列表
	 */
	public static SkillResponse from(List<SkillDefinition> skills) {
		List<SkillInfo> skillInfos = skills.stream()
			.map(s -> new SkillInfo(s.name(), s.description(), s.source().code(), s.argumentNames(), s.allowedTools()))
			.toList();
		return new SkillResponse(skillInfos);
	}

	/**
	 * 单个 Skill 信息。
	 *
	 * @param name Skill 名称
	 * @param description Skill 描述
	 * @param source 来源标识（{@code embedded} 内置 / {@code global} 全局级 / {@code project} 项目级）
	 * @param argumentNames 命名参数列表（可空）
	 * @param allowedTools 自动放行工具列表（可空）
	 */
	public record SkillInfo(String name, String description, String source, List<String> argumentNames,
			List<String> allowedTools) {
	}

}
