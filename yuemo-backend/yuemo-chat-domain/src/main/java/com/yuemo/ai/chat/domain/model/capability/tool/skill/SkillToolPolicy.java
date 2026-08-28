package com.yuemo.ai.chat.domain.model.capability.tool.skill;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * Skill 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 Skill 的领域决策规则：workspace 注入检查、skill 名非空检查。返回 {@link SkillDecision}（携带执行参数）或
 * {@link Reject}（携带拒绝原因）。
 * </p>
 *
 * <p>
 * <b>不做 IO</b>：Skill 加载（依赖 SkillRegistry）、参数替换、内嵌 shell 执行都是 IO，放 executor。 Policy 仅做纯领域校验。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> C{"skill 非空?"}
 *     C -- 否 --> R2["Reject(skill 参数不能为空)"]
 *     C -- 是 --> D["LoadSkill(skill, args)"]
 * ```
 * @formatter:on
 */
public class SkillToolPolicy implements ToolPolicy<SkillInput, SkillDecision> {

	/**
	 * 领域决策：workspace 注入检查 + skill 名非空检查。
	 * <p>
	 * 不做任何 IO 操作（不查 SkillRegistry、不加载 SKILL.md）。Skill 存在性与执行由 executor 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 Skill 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link SkillDecision}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<SkillInput> req) {
		SkillInput in = req.input();

		// 1. workspace 注入检查（executor 调 skillRegistry.findByName(name, workspace) 需要
		// workspace）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. skill 名非空检查（空名无法定位 SkillDefinition）
		if (in.skill() == null || in.skill().isBlank()) {
			return new Reject("错误: skill 参数不能为空。可用 skills 见能力清单。");
		}

		// 3. 构造 LoadSkill（args 允许为空）
		return new SkillDecision.LoadSkill(in.skill(), in.args());
	}

}
