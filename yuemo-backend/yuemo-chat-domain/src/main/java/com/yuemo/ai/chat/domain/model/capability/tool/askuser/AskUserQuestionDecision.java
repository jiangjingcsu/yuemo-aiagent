package com.yuemo.ai.chat.domain.model.capability.tool.askuser;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * AskUserQuestion 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link AskUserQuestionToolPolicy#decide}
 * 在领域校验通过后返回，{@code AskUserQuestionToolExecutor} 通过 {@code switch} 穷尽匹配 {@link AskUser}
 * 子类型，执行阻塞询问用户与答案格式化。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：AskUserQuestion 决策类型固定单一（向用户提问），sealed 带来编译期穷尽检查。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link AskUser} 携带已校验通过的问题列表，执行器无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface AskUserQuestionDecision extends Decision permits AskUserQuestionDecision.AskUser {

	/**
	 * 向用户提问决策。
	 *
	 * @param questions 已通过领域校验的问题列表（1-4 个问题，每问题 2-4 个选项，无重复 question 文本）
	 */
	record AskUser(List<AskUserQuestionInput.QuestionInput> questions) implements AskUserQuestionDecision {

	}

}
