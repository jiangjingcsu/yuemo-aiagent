package com.yuemo.ai.chat.domain.model.session;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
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
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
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
 * Turn 实体 —— Session 聚合内"当前进行中的一次对话轮次"的命令侧实体。
 * <p>
 * 承载 turn 生命周期状态机（进行中 / 失败标记 / subagent 父侧关系）以及 turn 内的 step 命令集合，
 * 由 Session 聚合根持有（{@code activeTurn} 字段，null 表示无进行中的 turn），{@code Session.startTurn}
 * 创建、{@code Session.endTurn}/{@code Session.failTurn} 消费后置空，不持久化。
 * </p>
 * <p>
 * step / 工具命令委托给 {@link Step} 实体产出事件，{@link #failStep} 时同步标记 turn 失败，
 * {@link #finish} 据此产出 TurnFailed 而非 TurnEnded。
 * </p>
 * <p>
 * 与投影侧的关系：对话内容视图（事件流 → SessionMessage 列表）由 {@code SessionProjector}
 * 独立承担，本实体只负责命令侧状态机与事件产出，不维护 step/text/tool 内容。
 * </p>
 * <p>
 * 生命周期与命令委托：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     S["startTurn 创建（注入 AgentSnapshot）"] --> R["RUNNING（failed=false）"]
 *     R -->|"startStep：先查 maxSteps"| CHK{"hasStepLimit && steps.size >= maxSteps?"}
 *     CHK -- "是" --> SLIM["仍创建收尾 Step + 置 endReason=STEP_LIMIT_REACHED"]
 *     CHK -- "否" --> ST["创建 Step，产出 StepStarted"]
 *     R -->|"endStep → Step.end"| SE["StepEnded"]
 *     R -->|"failStep → Step.fail + 标记 failed"| SF["StepFailed"]
 *     R -->|"retryStep → Step.retry"| SR["StepRetrying"]
 *     R -->|"工具事件 → Step.*"| TE["ToolStarted/Success/Failed/Truncated"]
 *     R -->|"completeText/Reasoning/Audio → Step.*"| CE["TextEnded/ReasoningEnded/AudioEnded/AudioFailed"]
 *     R -->|"markOutputTruncated"| OT["置 endReason=OUTPUT_TRUNCATED"]
 *     R -->|"endTurn"| E["TurnEnded（endReason 非 null 用其值，否则 NORMAL）"]
 *     R -->|"failTurn"| FE["TurnFailed（TURN_PARTIAL_FAILURE）"]
 *     F["failed=true"] -->|"endTurn"| FE
 * ```
 * @formatter:on
 */
public final class Turn {

	/** turn ID（独立生成，turn_ 前缀） */
	private final TurnId turnId;

	/**
	 * turn 启动时注入的 Agent 配置快照（不可变，turn 内不变）。
	 * <p>
	 * 驱动两类领域规则：step 数上限（{@link #startStep} 检查 {@link AgentSnapshot#hasStepLimit()}）、 TTS
	 * 编排配置 （应用层据此创建 TtsTriggerPolicy/TtsRequester）。 重放事件流时不重新检查规则，AgentSnapshot 不持久化到事件流。
	 * </p>
	 */
	private final AgentSnapshot agentSnapshot;

	/** 当前 turn 是否已有 StepFailed（{@link #failStep} 标记，{@link #finish} 据此产出 TurnFailed） */
	private boolean failed;

	/**
	 * 当前 turn 的可控终结原因（transient，不落库）。
	 * <p>
	 * {@link #startStep} 达到 step 上限时置为 {@link TurnEndReason#STEP_LIMIT_REACHED}；
	 * {@link Session#markOutputTruncated} 置为 {@link TurnEndReason#OUTPUT_TRUNCATED}。
	 * {@link #finish} 消费：failed 标记优先产出 TurnFailed；否则本字段非 null 时以本字段产出 {@code TurnEnded}，为
	 * null 时保持默认 {@link TurnEndReason#NORMAL}。
	 * </p>
	 */
	private TurnEndReason endReason;

	/** subagent 父侧关系信息（main agent 场景为 null） */
	private final ParentInfo parentInfo;

	/**
	 * 当前进行中的 step（单值指针，非集合）。
	 * <p>
	 * {@link #startStep} 置位，{@link #endStep}/{@link #failStep} 后置空（step 消亡，不保留对象）。 null
	 * 表示当前无进行中的 step。
	 * </p>
	 */
	private Step currentStep;

	/**
	 * 已创建的 step 计数（用于 {@code maxSteps} 上限检查）。
	 * <p>
	 * step 结束后 {@link #currentStep} 置空消亡，但计数保留（仍反映 turn 内已进行的 step 数）。
	 * </p>
	 */
	private int stepCount;

	/**
	 * 主构造器：接收完整 {@link AgentSnapshot}。
	 * <p>
	 * 由新 {@code Session.startTurn(userMessageId, agentSnapshot, model, parentInfo)} 调用，
	 * turn 启动时从 AgentRegistry 读取 AgentDefinition 构造快照注入。
	 * </p>
	 * @param turnId turn ID（非空）
	 * @param agentSnapshot agent 配置快照（非空）
	 * @param parentInfo subagent 父侧关系信息，main agent 传 null
	 */
	Turn(TurnId turnId, AgentSnapshot agentSnapshot, ParentInfo parentInfo) {
		if (turnId == null) {
			throw new IllegalArgumentException("turnId 不能为空");
		}
		if (agentSnapshot == null) {
			throw new IllegalArgumentException("agentSnapshot 不能为空");
		}
		this.turnId = turnId;
		this.agentSnapshot = agentSnapshot;
		this.parentInfo = parentInfo;
	}

	/** turn ID */
	public TurnId turnId() {
		return turnId;
	}

	/**
	 * turn 启动时注入的 Agent 配置快照（不可变）。
	 * <p>
	 * 应用层 {@code ChatStreamOrchestrator} 据此创建 per-step {@code MessageStreamHandler}（含
	 * TtsTriggerPolicy / TtsRequester 工厂）， {@code Turn.startStep} 据此检查 step 数上限。
	 * </p>
	 */
	public AgentSnapshot agentSnapshot() {
		return agentSnapshot;
	}

	/** 是否已有失败的 step */
	public boolean failed() {
		return failed;
	}

	/**
	 * 当前进行中的 step ID（单值指针，step 结束后置空消亡）。
	 * @return 当前 stepId，无进行中的 step 时返回 null
	 */
	public StepId currentStepId() {
		return currentStep != null ? currentStep.stepId() : null;
	}

	/** subagent 父侧关系信息，可 null（main agent） */
	public ParentInfo parentInfo() {
		return parentInfo;
	}

	// ============ step 命令（委托 Step 实体，产出事件） ============

	/**
	 * 开启新 step。 先做 step 数上限检查（领域规则内聚），再创建 {@link Step} 实体并产出 {@link StepStarted} 事件。
	 * <p>
	 * 领域规则（对齐设计文档 8.2 节）：当 {@link #agentSnapshot}
	 * 设置了上限（{@link AgentSnapshot#hasStepLimit()} 返回 true）且当前已创建 step 数达到上限时，
	 * 不再抛异常中断流程，而是：仍创建收尾 step（让 LLM 以 tool_choice=none 输出最终文本）， 并置 {@link #endReason} 为
	 * {@link TurnEndReason#STEP_LIMIT_REACHED}。上层 advisor 依据返回的 endReason 设置
	 * tool_choice=none，turn 最终以该 reason 可控终结。
	 * </p>
	 * <p>
	 * 重放语义：上限检查只在命令侧产出时执行，投影重放时不重新检查，直接应用事件流中的 StepStarted / TurnEnded。
	 * </p>
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param agent 当前 Agent 标识，可 null
	 * @param model 使用的模型选择器，可 null
	 * @param now 开启时间
	 * @return {@link StepStartOutcome}：含 StepStarted 事件与本次 step 开启时触发的 turn 终结原因 （正常开启为
	 * null，达到 step 上限时为 {@link TurnEndReason#STEP_LIMIT_REACHED}）
	 */
	public StepStartOutcome startStep(SessionId sessionId, String agent, ModelSelector model, Instant now) {
		// 1. step 数上限检查（领域规则内聚：超限不再抛异常，改为标记终结原因并仍创建收尾 step，
		// 让 LLM 以 tool_choice=none 输出最终文本）
		TurnEndReason reachedLimit = null;
		if (agentSnapshot.hasStepLimit() && stepCount >= agentSnapshot.maxSteps()) {
			reachedLimit = TurnEndReason.STEP_LIMIT_REACHED;
			this.endReason = reachedLimit;
		}
		// 2. 创建 Step 实体（单值 currentStep，step 结束后消亡）
		currentStep = new Step(StepId.create(), turnId);
		stepCount++;
		// 3. 产出 StepStarted 事件
		StepStarted started = currentStep.start(sessionId, agent, model, now);
		return new StepStartOutcome(started, reachedLimit);
	}

	/**
	 * 正常结束 step。 委托 {@link Step#end} 产出 {@link StepEnded} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 由 {@link #startStep} 分配的 stepId
	 * @param finish 结束原因
	 * @param cost 费用，可 null
	 * @param tokens Token 用量，可 null
	 * @param files 本 Step 触及的文件列表，可 null / 空列表
	 * @param now 结束时间
	 * @return StepEnded 事件
	 */
	public StepEnded endStep(SessionId sessionId, StepId stepId, FinishReason finish, Cost cost, TokenUsage tokens,
			List<String> files, Instant now) {
		StepEnded ended = requireStep(stepId).end(sessionId, finish, cost, tokens, files, now);
		// step 结束即消亡：置空 currentStep，不保留对象
		currentStep = null;
		return ended;
	}

	/**
	 * step 失败（不可重试错误 / 可重试错误超过重试次数）。 委托 {@link Step#fail} 产出 {@link StepFailed} 事件， 并同步标记
	 * turn 失败。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 失败的 step 标识
	 * @param error 错误信息
	 * @param now 失败时间
	 * @return StepFailed 事件
	 */
	public StepFailed failStep(SessionId sessionId, StepId stepId, ErrorInfo error, Instant now) {
		this.failed = true;
		StepFailed failedEvent = requireStep(stepId).fail(sessionId, error, now);
		// step 失败即消亡：置空 currentStep，不保留对象
		currentStep = null;
		return failedEvent;
	}

	/**
	 * step 重试（可重试错误，未超重试次数）。 委托 {@link Step#retry} 产出 {@link StepRetrying} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 重试的 step 标识
	 * @param attempt 第几次重试（从 1 开始，由 {@link Step#retry} 校验 ≥ 1）
	 * @param error 触发重试的错误信息
	 * @param now 重试时间
	 * @return StepRetrying 事件
	 */
	public StepRetrying retryStep(SessionId sessionId, StepId stepId, int attempt, ErrorInfo error, Instant now) {
		return requireStep(stepId).retry(sessionId, attempt, error, now);
	}

	// ============ 工具命令（委托 Step 实体，产出事件） ============

	/**
	 * 工具调用开始。 委托 {@link Step#startToolCall} 产出 {@link ToolStarted} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID（LLM tool_call.id 原值）
	 * @param tool 工具名称
	 * @param input 解析后的工具入参 Map
	 * @param provider 提供商标识，可 null
	 * @param now 调用开始时间
	 * @return ToolStarted 事件
	 */
	public ToolStarted startToolCall(SessionId sessionId, StepId stepId, ToolCallId callId, String tool,
			Map<String, Object> input, String provider, Instant now) {
		return requireStep(stepId).startToolCall(sessionId, callId, tool, input, provider, now);
	}

	/**
	 * 工具调用成功。 委托 {@link Step#finishToolCall} 产出 {@link ToolSuccess} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param result 工具执行结果
	 * @param provider 提供商标识，可 null
	 * @param now 调用完成时间
	 * @return ToolSuccess 事件
	 */
	public ToolSuccess finishToolCall(SessionId sessionId, StepId stepId, ToolCallId callId, String tool,
			ToolResult result, String provider, Instant now) {
		return requireStep(stepId).finishToolCall(sessionId, callId, tool, result, provider, now);
	}

	/**
	 * 工具调用失败。 委托 {@link Step#failToolCall} 产出 {@link ToolFailed} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 当前 step 标识
	 * @param callId 工具调用 ID
	 * @param tool 工具名称
	 * @param error 错误信息
	 * @param provider 提供商标识，可 null
	 * @param now 调用失败时间
	 * @return ToolFailed 事件
	 */
	public ToolFailed failToolCall(SessionId sessionId, StepId stepId, ToolCallId callId, String tool, ErrorInfo error,
			String provider, Instant now) {
		return requireStep(stepId).failToolCall(sessionId, callId, tool, error, provider, now);
	}

	/**
	 * 工具调用被 LLM 输出截断。 委托 {@link Step#truncateToolCall} 产出 {@link ToolTruncated} 事件。
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param stepId 当前 step 标识
	 * @param callId 被截断的 tool call ID
	 * @param toolName 被截断的工具名
	 * @param arguments 被截断的原始 arguments
	 * @param finishReason 触发截断的原始 finish_reason
	 * @param reasonDesc 面向用户的中文描述
	 * @param now 截断时间
	 * @return ToolTruncated 事件
	 */
	public ToolTruncated truncateToolCall(SessionId sessionId, StepId stepId, ToolCallId callId, String toolName,
			String arguments, String finishReason, String reasonDesc, Instant now) {
		return requireStep(stepId).truncateToolCall(sessionId, callId, toolName, arguments, finishReason, reasonDesc,
				now);
	}

	// ============ 完整事实命令委托（durable 事件产出，对齐设计文档 3.2 / 5.4 节） ============

	/**
	 * 文本流结束，委托 {@link Step#completeText} 产出 {@link TextEnded} 事件。
	 * <p>
	 * 由 {@code Session.completeText} 转发调用，{@code textId} 由应用层
	 * {@code MessageStreamHandler} 生成。
	 * </p>
	 * @param stepId 当前 step 标识
	 * @param textId 文本流 ID（由 Handler 生成，非空）
	 * @param text 完整文本（允许空字符串，但不允许 null）
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param now 完成时间
	 * @return TextEnded 事件
	 */
	public TextEnded completeText(StepId stepId, TextId textId, String text, SessionId sessionId, Instant now) {
		return requireStep(stepId).completeText(textId, text, sessionId, now);
	}

	/**
	 * 推理流结束，委托 {@link Step#completeReasoning} 产出 {@link ReasoningEnded} 事件。
	 * @param stepId 当前 step 标识
	 * @param reasoningId 推理流 ID（由 Handler 生成，非空）
	 * @param reasoningKey 从 metadata 解析推理内容时命中的 key（可为 null，老数据场景）
	 * @param text 完整推理文本（允许空字符串，但不允许 null）
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param now 完成时间
	 * @return ReasoningEnded 事件
	 */
	public ReasoningEnded completeReasoning(StepId stepId, ReasoningId reasoningId, String reasoningKey, String text,
			SessionId sessionId, Instant now) {
		return requireStep(stepId).completeReasoning(reasoningId, reasoningKey, text, sessionId, now);
	}

	// ============ turn 终结 ============

	/**
	 * 标记 turn 因输出截断而终结（transient 状态，不产出事件）。
	 * <p>
	 * 由 {@link Session#markOutputTruncated} 在 {@code onOutputTruncated} 回调中调用， 置
	 * {@link #endReason} 为 {@link TurnEndReason#OUTPUT_TRUNCATED}。 最终 {@link #finish}
	 * 消费该字段产出 {@code TurnEnded(OUTPUT_TRUNCATED)}。
	 * </p>
	 * <p>
	 * <b>先到先得</b>：仅当 {@link #endReason} 尚未设置时生效，不覆盖已存在的终结原因 （如
	 * {@link TurnEndReason#STEP_LIMIT_REACHED} 优先于 OUTPUT_TRUNCATED）。
	 * </p>
	 */
	public void markOutputTruncated() {
		if (this.endReason == null) {
			this.endReason = TurnEndReason.OUTPUT_TRUNCATED;
		}
	}

	/**
	 * 按 reason 产出 {@link TurnEnded}（用于用户取消等可控终结）。
	 * <p>
	 * 与 {@link #finish} 的区别：{@link #finish} 按 failed 标记 + endReason 字段在 TurnEnded /
	 * TurnFailed 间决策；本方法显式指定 reason，用于用户取消（{@link TurnEndReason#USER_CANCELLED}） 等需要特定
	 * reason 且不经过 endReason 字段的可控终结场景。
	 * </p>
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param reason 终结原因（非空）
	 * @param reasonDetail 补充说明，可 null
	 * @param now 终结时间
	 * @return TurnEnded 事件
	 */
	public TurnEnded finishWithReason(SessionId sessionId, TurnEndReason reason, String reasonDetail, Instant now) {
		return new TurnEnded(sessionId, turnId, reason, reasonDetail, now, parentInfo);
	}

	/**
	 * 终结当前 turn：按 failed 标记 + endReason 字段产出互斥的终结事件。
	 * <p>
	 * 领域规则：存在失败 step 时产出 {@link TurnFailed}（错误码
	 * {@link AppError#TURN_PARTIAL_FAILURE}）；否则若 {@link #endReason} 非 null 时以该 reason 产出
	 * {@link TurnEnded}，为 null 时默认 {@link TurnEndReason#NORMAL}。
	 * </p>
	 * @param sessionId 所属会话 ID（事件携带）
	 * @param now 终结时间
	 * @return TurnFailed 或 TurnEnded 事件
	 */
	public SessionEvent finish(SessionId sessionId, Instant now) {
		if (failed) {
			return new TurnFailed(sessionId, turnId, ErrorInfo.from(AppError.TURN_PARTIAL_FAILURE), now, parentInfo);
		}
		// endReason 优先级：非 null 时以该 reason 产出（STEP_LIMIT_REACHED / OUTPUT_TRUNCATED），
		// 为 null 时默认 NORMAL。
		TurnEndReason reason = endReason != null ? endReason : TurnEndReason.NORMAL;
		return new TurnEnded(sessionId, turnId, reason, null, now, parentInfo);
	}

	// ============ 私有方法 ============

	/**
	 * 按 stepId 校验并返回当前进行中的 step，不存在或已消亡时抛 IllegalStateException。
	 * <p>
	 * 领域不变式：所有 step / 工具事件必须归属当前进行中的 step——step 结束即消亡（{@link #currentStep} 置空），此后对旧 step
	 * 的调用属非法状态，fast-fail 第一时间暴露（而非静默丢弃）。
	 * </p>
	 */
	private Step requireStep(StepId stepId) {
		if (currentStep == null || !currentStep.stepId().equals(stepId)) {
			throw new IllegalStateException("step 不存在或已消亡: " + stepId);
		}
		return currentStep;
	}

}
