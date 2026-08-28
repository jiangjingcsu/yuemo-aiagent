package com.yuemo.ai.chat.domain.model.session.event;

/**
 * 会话事件类型字符串常量。
 * <p>
 * 集中定义所有 {@link SessionEvent} 子类型对应的 type 字符串（序列化标识）， 供 {@link SessionEventType}
 * 注解引用及测试/日志等场景复用，避免魔法字符串散落各处。
 * </p>
 * <p>
 * type 字符串对齐 opencode 协议格式 {@code session.next.<namespace>.<action>}， 详见
 * {@link SessionEvent}。需修改某个事件的 type 标识时，只需改本类对应常量值。
 * </p>
 * <p>
 * turn=message 模型：一次用户输入 = 一个 turn = 一条 AssistantMessage。TurnStarted/TurnEnded/TurnFailed
 * 标记 turn 边界，step 事件携带 turnId 归属到对应 turn。
 * </p>
 */
public final class SessionEventTypes {

	private SessionEventTypes() {
	}

	// Session 生命周期（4种，全 durable）
	public static final String PROMPTED = "session.next.prompted";

	public static final String PROMPT_ADMITTED = "session.next.prompt.admitted";

	public static final String CONTEXT_UPDATED = "session.next.context.updated";

	// Step（4种，3 durable + 1 live）
	public static final String STEP_STARTED = "session.next.step.started";

	public static final String STEP_ENDED = "session.next.step.ended";

	public static final String STEP_FAILED = "session.next.step.failed";

	/**
	 * Step 自动重试中（live-only，不持久化）。
	 * <p>
	 * LLM 流式响应失败后，advisor 在触发自动重试前推送本事件。前端据此清空当前 step 已累积的 text/reasoning
	 * chunk（避免重试后内容重复），并显示"正在重试（第 N 次）"状态。
	 * </p>
	 */
	public static final String STEP_RETRYING = "session.next.step.retrying";

	/**
	 * Step 数达上限（durable）。
	 * <p>
	 * turn 内 step 数达到 agent 配置上限（{@code maxSteps}）时产出，作为 turn 可控终结的语义信号。 紧随其后产出
	 * {@link #TURN_ENDED}（reason={@code STEP_LIMIT_REACHED}）闭合 turn。
	 * </p>
	 * <p>
	 * 与 {@link #TURN_FAILED} 的边界：step 上限是可控终结（turn 正常结束）， 走 {@link #TURN_ENDED}； 异常终结走
	 * {@link #TURN_FAILED}。
	 * </p>
	 */
	public static final String STEP_LIMIT_REACHED = "session.next.step.limit_reached";

	// Turn（3种，全 durable）-- turn=message 模型：标记一次 AI 回复的边界
	public static final String TURN_STARTED = "session.next.turn.started";

	public static final String TURN_ENDED = "session.next.turn.ended";

	public static final String TURN_FAILED = "session.next.turn.failed";

	// Text 流式（3种，2 durable + 1 live）
	public static final String TEXT_STARTED = "session.next.text.started";

	public static final String TEXT_DELTA = "session.next.text.delta";

	public static final String TEXT_ENDED = "session.next.text.ended";

	// Reasoning 流式（3种，2 durable + 1 live）
	public static final String REASONING_STARTED = "session.next.reasoning.started";

	public static final String REASONING_DELTA = "session.next.reasoning.delta";

	public static final String REASONING_ENDED = "session.next.reasoning.ended";

	// Audio 流式（4种，2 live + 2 durable）-- TTS 文字转语音的分段音频事件
	/**
	 * TTS 分段音频流开始（live-only）。TTS 触发策略命中时推送，携带分段 ID 与待合成文本。
	 */
	public static final String AUDIO_STARTED = "session.next.audio.started";

	/**
	 * TTS 分段音频流增量（live-only）。承载音频块字节数组，前端按 segmentId 聚合播放。
	 */
	public static final String AUDIO_DELTA = "session.next.audio.delta";

	/**
	 * TTS 分段音频流结束（durable）。TTS 合成完成时产出，携带分段元信息（含 audioRef/durationMs）， 便于回放时引用已持久化的音频文件。
	 */
	public static final String AUDIO_ENDED = "session.next.audio.ended";

	/**
	 * TTS 分段音频流失败（durable）。TTS 合成失败时产出，携带 ErrorInfo（含错误码、消息、可重试标记）。
	 */
	public static final String AUDIO_FAILED = "session.next.audio.failed";

	// Tool（4种，全 durable）-- 拆分为 ToolStarted + ToolSuccess + ToolFailed + ToolTruncated
	// 成功与失败的消息结构差别大（result vs error），合并到一个 record 会导致字段冗余（每次必有一个为
	// null），故按结构差异拆分。ToolTruncated 表示 LLM 输出截断导致的残缺 tool call（从未执行）。
	/**
	 * 工具开始事件。 与 {@link #TOOL_SUCCESS} / {@link #TOOL_FAILED} 配对。
	 */
	public static final String TOOL_STARTED = "session.next.tool.started";

	/**
	 * 工具成功事件（成功分支，携带 ToolResult）。
	 */
	public static final String TOOL_SUCCESS = "session.next.tool.success";

	/**
	 * 工具失败事件（失败分支，携带 ErrorInfo，错误码通过 error.code() 携带）。
	 */
	public static final String TOOL_FAILED = "session.next.tool.failed";

	/**
	 * 工具调用被 LLM 输出截断事件（durable）。
	 * <p>
	 * 当 LLM 因 {@code finish_reason=length}（max_tokens 截断）或 {@code pause_turn}（Anthropic
	 * 暂停） 未能发完 tool call 的 arguments 时触发。与 {@link #TOOL_FAILED} 的区别： TOOL_FAILED
	 * 是工具执行失败（已调用）； TOOL_TRUNCATED 是工具调用被截断（从未执行，arguments 不完整）。
	 * </p>
	 * <p>
	 * 落盘但不进入 ChatContext——残缺 tool call 若进入 ChatContext 会导致下一轮 LLM 请求 400。 前端据此展示被截断的工具
	 * 信息，并由 turn 的 finish=length/pause_turn 触发"继续"按钮。
	 * </p>
	 */
	public static final String TOOL_TRUNCATED = "session.next.tool.truncated";

	// Tool 结果预算裁剪（Layer 0）（1种，durable）-- 落盘 callId→preview 映射，重启回放恢复 preview 状态
	public static final String TOOL_RESULTS_BUDGETED = "session.next.tool.results.budgeted";

	// Tool 结果定稿冻结（Layer 0 seenIds）（1种，durable）-- 落盘 callId 集合，重启回放恢复 budgetSeenAt 状态
	public static final String TOOL_BUDGET_SEEN = "session.next.tool.budget.seen";

	// Tool 输出清理（Layer 1）（1种，durable）-- 落盘 callId 集合，重启回放恢复 clearedAt 状态
	public static final String TOOL_OUTPUTS_CLEARED = "session.next.tool.outputs.cleared";

	// Compaction（4种，3 durable + 1 live）
	public static final String COMPACTION_STARTED = "session.next.compaction.started";

	public static final String COMPACTION_ENDED = "session.next.compaction.ended";

	/**
	 * 压缩失败（durable）。
	 * <p>
	 * 与 {@link #COMPACTION_STARTED} 配对使用，闭合压缩事件语义。触发场景：无内容可压缩（COMPACT_SKIPPED）
	 * 或压缩执行异常（COMPACT_FAILED）。
	 * </p>
	 */
	public static final String COMPACTION_FAILED = "session.next.compaction.failed";

	/**
	 * 压缩警告（live-only）。
	 * <p>
	 * 累计 token 超过警告阈值时推送，提示前端上下文即将满。不持久化，前端重连时由下一次 doBeforeStream 推送恢复。
	 * </p>
	 */
	public static final String COMPACT_WARNING = "session.next.compaction.warning";

	/**
	 * 系统提示词过大告警（live-only）。
	 * <p>
	 * system 段 token 达到或超过自动压缩阈值时推送，提示前端需切换模型/精简系统提示词配置。 压缩无法裁掉 system
	 * 段，此时跳过压缩仅告警，避免压缩死循环。
	 * </p>
	 */
	public static final String SYSTEM_PROMPT_OVERSIZED = "session.next.compaction.system_oversized";

	// Session 元数据更新（1种，durable）
	/**
	 * 会话标题更新（durable）。
	 * <p>
	 * 由 TitleGenerator 生成标题后产出，落盘 + SSE 推送给前端更新侧边栏/列表。
	 * </p>
	 */
	public static final String SESSION_TITLE_UPDATED = "session.next.title.updated";

	// 用户问题询问（1种，live-only，仅 SSE 推送，AskUserQuestion 工具触发）
	public static final String USER_QUESTION_ASKED = "session.next.user_question.asked";

	// 权限询问（1种，live-only，仅 SSE 推送，PlanEnter/ExitPlanMode/Ask 权限决策触发）
	public static final String PERMISSION_ASKED = "session.next.permission.asked";

	// 询问超时（1种，live-only，AskUserQuestion / 权限询问共用，前端按 askId 关闭对应弹框）
	public static final String ASK_TIMED_OUT = "session.next.ask.timed_out";

	// 记忆召回可见性（1种，live-only）
	/**
	 * 记忆召回可见性指示（live-only）。
	 * <p>
	 * turn 启动调用记忆两级召回后推送，携带本次注入记忆条数。前端据此展示「已召回 N 条记忆」的轻量提示， 让用户感知记忆系统是否在生效（对齐 hermes
	 * {@code describe_recall} 的确定性召回指示，不依赖模型是否提及）。
	 * </p>
	 */
	public static final String MEMORY_RECALLED = "session.next.memory.recalled";

	// Workflow 工作流（4种，全 live-only）-- 后台运行进度实时推送；运行状态由编排层快照/state.json 持久化
	/**
	 * 工作流启动（live-only）。后台 run 开始时推送，携带 runId 与工作流名。
	 */
	public static final String WORKFLOW_STARTED = "session.next.workflow.started";

	/**
	 * 工作流子代理进度（live-only）。agent started/done/progress 时推送，携带 agentId/label/phase/status。
	 */
	public static final String WORKFLOW_AGENT_PROGRESS = "session.next.workflow.agent_progress";

	/**
	 * 工作流阶段切换（live-only）。phase started/done 时推送。
	 */
	public static final String WORKFLOW_PHASE_CHANGED = "session.next.workflow.phase";

	/**
	 * 工作流终结（live-only）。run 完成/失败/取消时推送，携带终态与返回值/错误。
	 */
	public static final String WORKFLOW_ENDED = "session.next.workflow.ended";

}
