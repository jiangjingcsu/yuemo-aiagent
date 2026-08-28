package com.yuemo.ai.chat.domain.model.capability.tool.askuser;

import java.util.List;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolInput;

/**
 * AskUserQuestion 工具输入参数（对齐 Claude Code AskUserQuestion 协议）。
 *
 * <p>
 * 当 Agent 遇到真正需要用户决策的问题时，通过本参数提交问题列表。工具将阻塞当前线程等待用户在前端选择答案后回复。
 * </p>
 *
 * <p>
 * <b>问题约束</b>（由 {@link AskUserQuestionToolPolicy} 校验）：
 * <ul>
 * <li>每次调用 1-4 个问题</li>
 * <li>每个问题 2-4 个选项</li>
 * <li>系统自动提供 "Other" 选项，不要在 options 中包含</li>
 * </ul>
 * </p>
 *
 * @param questions 问题列表（1-4 个问题）
 */
public record AskUserQuestionInput(List<QuestionInput> questions) implements ToolInput {

	/**
	 * 单个问题。
	 *
	 * @param question 问题文本（完整、清晰、以问号结尾，不可重复）
	 * @param header 短标签（最多 12 字符，如 "Auth method"）
	 * @param options 选项列表（2-4 个，不要包含 "Other"，系统自动提供）
	 * @param multiSelect 是否允许多选
	 */
	public record QuestionInput(String question, String header, List<OptionInput> options, boolean multiSelect) {

	}

	/**
	 * 选项。
	 *
	 * @param label 显示文本（1-5 词，简洁描述选择，非空）
	 * @param description 说明（选项的含义或选择后的影响，非空）
	 * @param preview 预览内容（可选，用于 mockup/代码片段/视觉对比，当前项目前端不渲染但接收）
	 */
	public record OptionInput(String label, String description, String preview) {

	}

}
