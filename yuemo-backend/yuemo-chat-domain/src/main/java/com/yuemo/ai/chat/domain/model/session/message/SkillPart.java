package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeName;

/**
 * 技能 chip —— 用户在输入框通过 slash 菜单选中的技能。
 * <p>
 * 仅携带前端 chip 的元数据（name + source），后端处理时通过 {@code SkillRegistry.findByName} 取实际
 * {@code SkillDefinition.content} 注入到消息文本。source 字段为前端传入的元数据， 后端处理时忽略（实际 source 以
 * SkillRegistry 返回为准），仅用于审计与未来扩展。
 * </p>
 *
 * @param name 技能名称（不可为空，对应 SkillDefinition.name）
 * @param source 来源标识（{@code embedded|global|project}，前端 chip 元数据，后端处理时忽略）
 */
@JsonTypeName(MessagePart.SKILL)
public record SkillPart(String name, String source) implements MessagePart {

	public SkillPart {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("Skill name 不能为空");
		}
	}

}
