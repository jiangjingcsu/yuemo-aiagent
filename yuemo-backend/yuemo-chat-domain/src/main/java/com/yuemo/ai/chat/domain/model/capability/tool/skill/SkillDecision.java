package com.yuemo.ai.chat.domain.model.capability.tool.skill;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * Skill 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link SkillToolPolicy#decide} 在领域校验通过后返回，{@code SkillToolExecutor} 通过 {@code switch}
 * 穷尽匹配决策类型，加载 SKILL.md 并执行参数替换与内嵌 shell。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：当前仅 {@link LoadSkill} 一个子类型。新增决策类型需修改本接口的 permits 列表， sealed
 * 带来的编译期穷尽检查收益大于开闭原则的让步。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link LoadSkill} 携带 executor 加载 SKILL.md 所需的全部参数（skill 名 + args）。
 * workspace 等 IO 上下文从 {@code ToolExecutionContext.request()} 取，不放入 Decision。
 * </p>
 */
public sealed interface SkillDecision extends Decision permits SkillDecision.LoadSkill {

	/**
	 * 加载并执行 Skill 决策。
	 *
	 * @param skill Skill 名称（已通过非空校验）
	 * @param args 传给 Skill 的参数（可空）
	 */
	record LoadSkill(String skill, String args) implements SkillDecision {
	}

}
