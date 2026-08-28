package com.yuemo.ai.chat.domain.model.session;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.event.StepFailed;
import com.yuemo.ai.chat.domain.model.session.event.StepRetrying;
import com.yuemo.ai.chat.domain.model.session.event.StepStarted;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.ToolTruncated;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.Cost;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * Step 实体 —— Turn 聚合内一次 LLM 调用步骤的命令侧实体。
 * <p>
 * 承载 step 生命周期与工具调用的领域逻辑（校验 + 事件产出），由 {@link Turn} 实体持有
 * （turn 内可含多个 step，多轮工具调用循环），{@code Turn.startStep} 创建，不持久化。
 * </p>
 * <p>
 * 领域规则：
 * </p>
 * <ul>
 * <li>step 必须归属某个 turn（构造时绑定 turnId）</li>
 * <li>工具调用（ToolStarted/Success/Failed/Truncated）必须归属已创建的 step——由 {@link Turn#requireStep}
 * 保证，杜绝游离于 step 之外的工具事件</li>
 * <li>重试次数 attempt 必须 ≥ 1</li>
 * </ul>
 * <p>
 * 与投影侧的关系：step 的内容视图（text/reasoning/tool 状态）由 {@code SessionProjector} 独立承担，
 * 本实体只负责命令侧校验与事件产出，不维护 step 内容状态。
 * </p>
 * <p>
 * 事件产出流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     SS["Turn.startStep"] --> S1["new Step(stepId, turnId)"]
 *     S1 --> E1["start → StepStarted"]
 *     E1 -->|"end"| E2["end → StepEnded"]
 *     E1 -->|"fail"| E3["fail → StepFailed"]
 *     E1 -->|"retry(attempt≥1)"| E4["retry → StepRetrying"]
 *     E1 -->|"工具事件"| E5["startToolCall/finishToolCall/failToolCall/truncateToolCall → Tool* 事件"]
 *     E1 -->|"完整事实命令"| E6["completeText/completeReasoning/completeAudio/failAudio → TextEnded/ReasoningEnded/AudioEnded/AudioFailed"]
 * ```
 * @formatter:on
 */
public final class Step {

	/** step ID（独立生成，step_ 前缀，由 {@link Turn#startStep} 分配） */
	private final StepId stepId;

	/** 归属的 turn ID（构造时绑定，step 领域不变式：step 必须存在于某个 turn 内） */
	private final TurnId turnId;

	Step(StepId stepId, TurnId turnId) {
		if (stepId == null) {
			throw new IllegalArgumentException("stepId 不能为空");
		}
		if (turnId == null) {
			throw new IllegalArgumentException("turnId 不能为空");
		}
		this.stepId = stepId;
		this.turnId = turnId;
	}

	/** step ID */
	public StepId stepId() {
		return stepId;
	}

	/** 归属的 turn ID */
	public TurnId turnId() {
		return turnId;
	}

	// ============ step 生命周期（产出事件） ============

	/**
	 * 开启 step。 产出 {@link StepStarted} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param agent 当前 Agent 标识，可 null
	 * @param model 使用的模型选择器，可 null
	 * @param now 开启时间
	 * @return StepStarted 事件
	 */
	public StepStarted start(SessionId sessionId, String agent, ModelSelector model, Instant now) {
		return new StepStarted(sessionId, turnId, stepId, agent, model, now);
	}

	/**
	 * 正常结束 step。 产出 {@link StepEnded} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param finish 结束原因
	 * @param cost 费用，可 null
	 * @param tokens Token 用量，可 null
	 * @param files 本 Step 触及的文件列表，可 null / 空列表
	 * @param now 结束时间
	 * @return StepEnded 事件
	 */
	public StepEnded end(SessionId sessionId, FinishReason finish, Cost cost, TokenUsage tokens, List<String> files,
			Instant now) {
		return new StepEnded(sessionId, turnId, stepId, finish, cost, tokens, files, now);
	}

	/**
	 * step 失败（不可重试错误 / 可重试错误超过重试次数）。 产出 {@link StepFailed} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param error 错误信息
	 * @param now 失败时间
	 * @return StepFailed 事件
	 */
	public StepFailed fail(SessionId sessionId, ErrorInfo error, Instant now) {
		return new StepFailed(sessionId, turnId, stepId, error, now);
	}

	/**
	 * step 重试（可重试错误，未超重试次数）。 产出 {@link StepRetrying} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param attempt 第几次重试（从 1 开始）
	 * @param error 触发重试的错误信息
	 * @param now 重试时间
	 * @return StepRetrying 事件
	 */
	public StepRetrying retry(SessionId sessionId, int attempt, ErrorInfo error, Instant now) {
		if (attempt < 1) {
			throw new IllegalArgumentException("attempt 必须 >= 1: " + attempt);
		}
		return new StepRetrying(sessionId, turnId, stepId, attempt, error, now);
	}

	// ============ 工具调用（step 上下文内，产出事件） ============

	/**
	 * 工具调用开始。 产出 {@link ToolStarted} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param callId 工具调用 ID（LLM tool_call.id 原值）
	 * @param tool 工具名称
	 * @param input 解析后的工具入参 Map
	 * @param provider 提供商标识，可 null
	 * @param now 调用开始时间
	 * @return ToolStarted 事件
	 */
	public ToolStarted startToolCall(SessionId sessionId, ToolCallId callId, String tool, Map<String, Object> input,
			String provider, Instant now) {
		return new ToolStarted(sessionId, turnId, stepId, callId, tool, input, provider, now);
	}

	/**
	 * 工具调用成功。 产出 {@link ToolSuccess} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param result 工具执行结果
	 * @param provider 提供商标识，可 null
	 * @param now 调用完成时间
	 * @return ToolSuccess 事件
	 */
	public ToolSuccess finishToolCall(SessionId sessionId, ToolCallId callId, String tool, ToolResult result,
			String provider, Instant now) {
		return new ToolSuccess(sessionId, turnId, stepId, callId, tool, result, provider, now);
	}

	/**
	 * 工具调用失败。 产出 {@link ToolFailed} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param error 错误信息
	 * @param provider 提供商标识，可 null
	 * @param now 调用失败时间
	 * @return ToolFailed 事件
	 */
	public ToolFailed failToolCall(SessionId sessionId, ToolCallId callId, String tool, ErrorInfo error,
			String provider, Instant now) {
		return new ToolFailed(sessionId, turnId, stepId, callId, tool, error, provider, now);
	}

	/**
	 * 工具调用被 LLM 输出截断。 产出 {@link ToolTruncated} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param callId 被截断的 tool call ID
	 * @param toolName 被截断的工具名
	 * @param arguments 被截断的原始 arguments
	 * @param finishReason 触发截断的原始 finish_reason
	 * @param reasonDesc 面向用户的中文描述
	 * @param now 截断时间
	 * @return ToolTruncated 事件
	 */
	public ToolTruncated truncateToolCall(SessionId sessionId, ToolCallId callId, String toolName, String arguments,
			String finishReason, String reasonDesc, Instant now) {
		return new ToolTruncated(sessionId, turnId, stepId, callId, toolName, arguments, finishReason, reasonDesc, now);
	}

	// ============ 完整事实命令（durable 事件产出，对齐设计文档 3.3 / 5.4 节） ============
	// 由应用层 MessageStreamHandler 在流式输出完成时调用，领域层只接收"完整事实"，不感知流式状态。
	// textBuffer / consumedOffset / segmentSeq 等流式状态归 Handler，Step 不持有。

	/**
	 * 文本流结束，产出 {@link TextEnded} 事件（携带完整文本，durable 持久化）。
	 * <p>
	 * 由 {@code MessageStreamHandler.completeText()} 在 LLM 文本输出结束时调用。 {@code textId} 由
	 * Handler 在首次收到 text delta 时生成（{@link TextId#create()}），complete 时透传给领域层。
	 * 完整文本经本事件持久化， 投影重建时直接从 {@code TextEnded.text} 恢复 AssistantMessage 文本内容块，无需重放
	 * {@code TextDelta}。
	 * </p>
	 * @param textId 文本流 ID（由 Handler 生成，非空）
	 * @param text 完整文本（允许空字符串，但不允许 null）
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param now 完成时间
	 * @return TextEnded 事件
	 */
	public TextEnded completeText(TextId textId, String text, SessionId sessionId, Instant now) {
		return new TextEnded(sessionId, turnId, stepId, textId, text, now);
	}

	/**
	 * 推理流结束，产出 {@link ReasoningEnded} 事件（携带完整推理文本，durable 持久化）。
	 * <p>
	 * 语义同 {@link #completeText}，区别仅在于产出推理文本事件。{@code reasoningId} 由 Handler 生成。
	 * </p>
	 * @param reasoningId 推理流 ID（由 Handler 生成，非空）
	 * @param reasoningKey 从 metadata 解析推理内容时命中的 key（可为 null，老数据场景）
	 * @param text 完整推理文本（允许空字符串，但不允许 null）
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param now 完成时间
	 * @return ReasoningEnded 事件
	 */
	public ReasoningEnded completeReasoning(ReasoningId reasoningId, String reasoningKey, String text,
			SessionId sessionId, Instant now) {
		return new ReasoningEnded(sessionId, turnId, stepId, reasoningId, reasoningKey, text, now);
	}

}
