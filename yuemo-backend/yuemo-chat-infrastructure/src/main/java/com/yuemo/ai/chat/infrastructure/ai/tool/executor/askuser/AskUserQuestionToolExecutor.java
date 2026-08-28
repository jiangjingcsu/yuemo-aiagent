package com.yuemo.ai.chat.infrastructure.ai.tool.executor.askuser;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionInput.QuestionInput;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * AskUserQuestion 工具执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link AskUserQuestionDecision.AskUser}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.askuser.AskUserQuestionToolPolicy}
 * 决策产生），执行：序列化 questions JSON → 通过 {@code ctx.callbacks().onUserQuestionAsk(questionsJson)} 回调
 * application 层（阻塞等待用户回复） → 格式化答案文本返回 LLM。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 Jackson 序列化与回调委托，不接触任何领域 ID（sessionId/turnId/stepId）。 对齐
 * "Spring AI 只管 LLM 产生数据 + 回调通知领域"的隔离原则——所有领域 ID 由 application 层 {@code OrchestratorStreamCallbacks}
 * 从 session 聚合根自查。
 * </p>
 *
 * <p>
 * 阻塞-回复时序：
 * </p>
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Exec as AskUserQuestionToolExecutor
 *     participant CB as StreamCallbacks
 *     participant App as OrchestratorStreamCallbacks
 *     participant FE as 前端
 *     Exec->>CB: onUserQuestionAsk(questionsJson)
 *     CB->>App: 调实现
 *     App->>FE: SSE push session.next.user_question.asked
 *     FE->>App: POST /api/session/{id}/questions/{askId}/resolve
 *     App-->>CB: 返回 answers Map
 *     CB-->>Exec: 返回 answers Map
 *     Exec->>Exec: 格式化答案文本
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class AskUserQuestionToolExecutor implements ToolExecutor<AskUserQuestionDecision> {

	private final ObjectMapper objectMapper;

	/**
	 * 构造器，注入 Jackson 序列化器。
	 * @param objectMapper Jackson 序列化器（用于序列化 questions JSON 传给 callbacks）
	 */
	public AskUserQuestionToolExecutor(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Override
	public ToolType supportType() {
		return ToolType.ASK_USER_QUESTION;
	}

	/**
	 * 执行向用户提问决策（回调委托）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link AskUserQuestionDecision} 的 sealed 子类型，编译期保证覆盖所有情况。
	 * </p>
	 * @param decision 领域决策（携带已校验的问题列表）
	 * @param ctx 执行上下文（携带 callbacks）
	 * @return 执行结果（text 为格式化后的用户答案，无 structured）
	 */
	@Override
	public ToolExecutionResult execute(AskUserQuestionDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case AskUserQuestionDecision.AskUser d -> askUser(d, ctx);
		};
	}

	/**
	 * 回调 application 层阻塞询问用户并格式化答案。
	 * <p>
	 * application 层 {@code onUserQuestionAsk} 实现内部已 catch InterruptedException/其他异常并返回空
	 * Map， 本方法无需再 catch。空 Map 视为用户未回复或异常，按"未回复"格式化。
	 * </p>
	 * @param d 向用户提问决策
	 * @param ctx 执行上下文
	 * @return 执行结果（text 为格式化后的答案文本，无 structured）
	 */
	private ToolExecutionResult askUser(AskUserQuestionDecision.AskUser d, ToolExecutionContext ctx) {
		List<QuestionInput> questions = d.questions();
		log.info("[ASK-USER] 询问用户 {} 个问题", questions.size());

		// 序列化 questions JSON 传给 callbacks（前端按 schema 自行解析渲染）
		String questionsJson;
		try {
			questionsJson = objectMapper.writeValueAsString(questions);
		}
		catch (Exception e) {
			log.error("[ASK-USER] 序列化 questions 失败", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "序列化 questions 失败: " + e.getMessage());
		}

		try {
			Map<String, String> answers = ctx.callbacks().onUserQuestionAsk(questionsJson);
			return ToolExecutionResult.successText(formatAnswers(questions, answers));
		}
		catch (Exception e) {
			log.error("[ASK-USER] 用户问题询问回调异常", e);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "用户问题询问失败: " + e.getMessage());
		}
	}

	/**
	 * 格式化用户答案为文本返回给 LLM。
	 * <p>
	 * <b>key 约定</b>：answers map 的 key 为 question 文本（见 {@code onUserQuestionAsk} 的返回值约定），
	 * value 为用户选择的 label（多选时为逗号分隔的 label 列表）。
	 * </p>
	 * @param questions 问题列表
	 * @param answers 用户答案 map（可能为 null/空，前端异常请求或异常时）
	 * @return 格式化文本
	 */
	private String formatAnswers(List<QuestionInput> questions, Map<String, String> answers) {
		// 前端异常请求（null body）或 application 层异常会导致 answers 为 null/空，做 null 防御视为空 map
		Map<String, String> safeAnswers = (answers == null) ? Map.of() : answers;
		StringBuilder sb = new StringBuilder("用户回复：\n\n");
		for (QuestionInput q : questions) {
			String answer = safeAnswers.getOrDefault(q.question(), "（未回复）");
			sb.append("- **").append(q.question()).append("**\n");
			sb.append("  → ").append(answer).append("\n\n");
		}
		// 引导 LLM 带着答案继续推进任务，避免收到答案后 finish=stop 反问"下一步要做什么"。
		// 对齐 opencode question.ts 的 "You can now continue with the user's answers in
		// mind."，
		// 但更强一点——实测 LLM 倾向于在收到答案后停下，需要明确指令驱动其继续。
		sb.append("---\n");
		sb.append("请基于以上答案继续推进任务，不要停下反问用户\"下一步要做什么\"。\n");
		sb.append("若答案存在矛盾或确实无法从答案推断后续动作，才允许停下询问澄清。\n");
		return sb.toString().trim();
	}

}
