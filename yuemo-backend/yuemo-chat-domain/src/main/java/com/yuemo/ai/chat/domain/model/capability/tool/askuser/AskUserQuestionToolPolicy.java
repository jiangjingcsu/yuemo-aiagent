package com.yuemo.ai.chat.domain.model.capability.tool.askuser;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;
import com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionInput.OptionInput;
import com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionInput.QuestionInput;

/**
 * AskUserQuestion 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 AskUserQuestion 的领域决策规则：questions 非空检查、问题数量 1-4 校验、每问题选项 2-4 校验、question 文本非空与去重校验、
 * option 的 label/description 非空校验。 返回 {@link AskUserQuestionDecision.AskUser}（携带问题列表）或
 * {@link Reject}（携带拒绝原因）。 真正的阻塞询问用户 IO 由 infrastructure 层的 {@code AskUserQuestionToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>不参与 pattern 匹配</b>：问题文本非文件路径/命令，按工具名 permission 匹配即可（继承
 * {@link ToolPolicy#extractPermissionInput} 默认实现返回 null）。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"questions 非空?"}
 *     B -- 否 --> R1["Reject(questions 不能为空)"]
 *     B -- 是 --> C{"数量 1-4?"}
 *     C -- 否 --> R2["Reject(数量超限)"]
 *     C -- 是 --> D["遍历问题校验"]
 *     D --> E{"question 非空+不重复?"}
 *     E -- 否 --> R3["Reject(question 非法)"]
 *     E -- 是 --> F{"options 数量 2-4?"}
 *     F -- 否 --> R4["Reject(options 数量非法)"]
 *     F -- 是 --> G{"label/description 非空?"}
 *     G -- 否 --> R5["Reject(label/description 非法)"]
 *     G -- 是 --> H["AskUser(questions)"]
 * ```
 * @formatter:on
 */
public class AskUserQuestionToolPolicy implements ToolPolicy<AskUserQuestionInput, AskUserQuestionDecision> {

	/** 单次调用最大问题数量（对齐 description.md 第 18 行约束） */
	private static final int MAX_QUESTIONS = 4;

	/** 单个问题选项最小数量（对齐 description.md 第 19 行约束） */
	private static final int MIN_OPTIONS = 2;

	/** 单个问题选项最大数量（对齐 description.md 第 19 行约束） */
	private static final int MAX_OPTIONS = 4;

	/**
	 * 领域决策：questions 非空 + 数量限制 + 每问题选项数量限制 + question 文本非空与去重 + option 字段非空。
	 * <p>
	 * 不做任何 IO 操作（不推送 SSE、不阻塞等待回复）。真正的用户询问由 executor 执行。
	 * </p>
	 * @param tool 工具聚合根（当前 AskUserQuestion 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link AskUserQuestionDecision.AskUser}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<AskUserQuestionInput> req) {
		AskUserQuestionInput in = req.input();
		List<QuestionInput> questions = in.questions();

		// 1. questions 非空检查
		if (questions == null || questions.isEmpty()) {
			return new Reject("错误: questions 不能为空（至少 1 个问题）");
		}
		if (questions.size() > MAX_QUESTIONS) {
			return new Reject("错误: questions 数量超出上限（最多 " + MAX_QUESTIONS + " 个，实际 " + questions.size() + " 个）");
		}

		// 2. 逐问题校验
		Set<String> seenQuestions = new HashSet<>();
		for (int i = 0; i < questions.size(); i++) {
			QuestionInput q = questions.get(i);

			// 2.1 question 文本非空校验
			if (q.question() == null || q.question().isBlank()) {
				return new Reject("错误: 第 " + (i + 1) + " 个问题的 question 文本不能为空");
			}

			// 2.2 question 文本不可重复（answers map 以 question 文本为 key，重复会读到错误答案）
			// 归一化去重：strip + toLowerCase，避免"Auth method?"与"auth method?"被判不同
			if (!seenQuestions.add(q.question().strip().toLowerCase(Locale.ROOT))) {
				return new Reject("错误: 第 " + (i + 1) + " 个问题的 question 文本与前文重复: " + q.question());
			}

			// 2.3 options 数量校验
			int optSize = (q.options() == null) ? 0 : q.options().size();
			if (optSize < MIN_OPTIONS || optSize > MAX_OPTIONS) {
				return new Reject(
						"错误: 第 " + (i + 1) + " 个问题的 options 数量必须在 " + MIN_OPTIONS + "-" + MAX_OPTIONS + " 之间");
			}

			// 2.4 option 的 label/description 非空校验
			for (int j = 0; j < q.options().size(); j++) {
				OptionInput opt = q.options().get(j);
				if (opt == null || opt.label() == null || opt.label().isBlank()) {
					return new Reject("错误: 第 " + (i + 1) + " 个问题的第 " + (j + 1) + " 个 option 的 label 不能为空");
				}
				if (opt.description() == null || opt.description().isBlank()) {
					return new Reject("错误: 第 " + (i + 1) + " 个问题的第 " + (j + 1) + " 个 option 的 description 不能为空");
				}
			}
		}

		return new AskUserQuestionDecision.AskUser(questions);
	}

}
