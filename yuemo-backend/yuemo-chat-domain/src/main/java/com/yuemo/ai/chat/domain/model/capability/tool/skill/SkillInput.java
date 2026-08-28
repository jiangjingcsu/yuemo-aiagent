package com.yuemo.ai.chat.domain.model.capability.tool.skill;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * Skill 工具输入参数。
 * <p>
 * Skill 工具加载指定 SKILL.md 正文，执行参数替换（$ARGUMENTS/$foo/${SKILL_DIR}）与内嵌 shell（```!command```），
 * 返回结构化输出。可用 skills 列表通过系统提示词的能力清单告知 LLM。
 * </p>
 *
 * @param skill 要执行的 Skill 名称（见能力清单中的 skills 列表，必填）
 * @param args 传给 Skill 的参数（可选）。SKILL.md 文档会声明支持的参数格式。
 */
public record SkillInput(String skill, String args) implements ToolInput {

}
