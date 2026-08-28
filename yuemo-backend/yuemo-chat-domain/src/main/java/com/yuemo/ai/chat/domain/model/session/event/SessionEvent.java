package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 会话事件 -- 36 种变体的 sealed interface，按 namespace 分组。
 * <p>
 * 对齐 opencode packages/schema/src/session-event.ts。 事件是事实（fact），不可修改。Message
 * 是事件的投影（projection）。
 * </p>
 * <p>
 * turn=message 模型：一次用户输入 = 一个 turn = 一条 AssistantMessage。TurnStarted/TurnEnded/TurnFailed
 * 标记 turn 边界（投影器据此创建/finalize turn builder）；一个 turn 内可含多个 step（多轮工具调用），step 事件 携带 turnId
 * 归属到对应 turn。所有 step 的内容聚合到同一条 AssistantMessage。
 * </p>
 * <p>
 * 事件分组： - Session 生命周期（2种，全 durable） - Turn（3种，全 durable） - Step（4种，3 durable + 1 live） -
 * Text 流式（3种，2 durable + 1 live） - Reasoning 流式（3种，2 durable + 1 live） - Audio 流式 （4种，2
 * durable + 2 live）-- TTS 分段音频事件，Started/Delta 为 live 投影，Ended/Failed 为 durable 事实 -
 * Tool（4种，全 durable） - Tool 结果预算裁剪（Layer 0）（1种，durable） - Tool 结果定稿冻结（Layer 0 seenIds）
 * （1种，durable） - Tool 输出清理（Layer 1）（1种，durable） - Compaction（4种，3 durable + 1 live） -
 * 系统提示词过大告警（1种，live-only） - 用户问题询问（1种，live-only） - 权限询问（1种，live-only） - 询问超时
 * （1种，live-only） - 上下文统计更新（1种，live-only，每轮 doBeforeStream 推送，合并原 ContextChangedSignal 职责）
 * - 会话标题更新（1种，durable）
 * </p>
 */
public sealed interface SessionEvent permits
		// Session 生命周期（2种）
		Prompted, PromptAdmitted,
		// Turn（3种）-- turn=message 模型：标记一次 AI 回复的边界
		TurnStarted, TurnEnded, TurnFailed,
		// Step（4种）-- step 边界
		StepStarted, StepEnded, StepFailed, StepRetrying,
		// Text 流式（3种）
		TextStarted, TextDelta, TextEnded,
		// Reasoning 流式（3种）
		ReasoningStarted, ReasoningDelta, ReasoningEnded,
		// Audio 流式（4种，2 live + 2 durable）-- TTS 分段音频事件：
		// Started/Delta 是流式投影（transient），Ended/Failed 是领域事实（durable，记录分段元信息/失败事实）
		AudioStarted, AudioDelta, AudioEnded, AudioFailed,
		// Tool（4种，全 durable）-- 拆分模型：ToolStarted + ToolSuccess + ToolFailed +
		// ToolTruncated
		// 成功与失败的消息结构差别大（result vs error），合并到一个 record 会导致字段冗余
		ToolStarted, ToolSuccess, ToolFailed, ToolTruncated,
		// Tool 结果预算裁剪（Layer 0）（1种，durable）-- 落盘 callId→preview 映射，重启回放恢复 preview 状态
		ToolResultsBudgeted,
		// Tool 结果定稿冻结（Layer 0 seenIds）（1种，durable）-- 落盘 callId 集合，重启回放恢复 budgetSeenAt 状态
		ToolBudgetSeen,
		// Tool 输出清理（Layer 1）（1种，durable）-- 落盘 callId 集合，重启回放恢复 clearedAt 状态
		ToolOutputsCleared,
		// Compaction（4种，3 durable + 1 live）—— CompactionFailed 与 CompactionStarted
		// 配对闭合压缩语义；CompactionWarning 为 live-only 警告信号
		CompactionStarted, CompactionEnded, CompactionFailed, CompactionWarning,
		// 系统提示词过大告警（1种，live-only）-- system 段超阈值时跳过压缩仅告警，避免压缩死循环
		SystemPromptOversized,
		// 用户问题询问（1种，live-only，仅 SSE 推送）
		UserQuestionAsked,
		// 权限询问（1种，live-only，仅 SSE 推送）
		PermissionAsked,
		// 询问超时（1种，live-only，用户问题询问 / 权限询问共用）
		AskTimedOut,
		// 上下文统计更新（1种，live-only，每轮 doBeforeStream 推送）。
		// 设计文档决策矩阵第 20 条：原 ContextChangedSignal 已删除，
		// 上下文变化量推送职责合并到 ContextUpdated（由 ChatContext 创造、应用层发布）。
		ContextUpdated,
		// 会话标题更新（1种，durable，落盘 + SSE 推送）
		SessionTitleUpdated,
		// 记忆召回可见性（1种，live-only，每轮记忆召回后推送）
		MemoryRecalled,
		// 工作流后台运行（4种，全 live-only，仅 SSE 推送；运行状态由编排层快照持久化）
		WorkflowStarted, WorkflowAgentProgress, WorkflowPhaseChanged, WorkflowEnded {

	/** 会话 ID */
	SessionId sessionId();

	/** 时间戳 */
	Instant timestamp();

	/**
	 * 事件类型字符串（序列化标识），如 "session.next.text.delta"。
	 * <p>
	 * 由 {@link SessionEventType} 注解驱动，{@link SessionEventTypeRegistry} 反射提供。
	 * 领域事件自描述类型，避免调用方反向查注册表。
	 * </p>
	 * @return 事件类型字符串
	 */
	default String type() {
		return SessionEventTypeRegistry.typeOf(getClass());
	}

	/**
	 * 是否持久化到事件流（事件语义属性）。
	 * <p>
	 * 由 {@link SessionEventType} 注解驱动，{@link SessionEventTypeRegistry} 反射提供。 TextDelta 等
	 * live 事件天然不持久化，ToolStarted 等关键事件天然持久化--语义属性归事件自身，不外包给基础设施。
	 * </p>
	 * @return true 表示持久化到事件流
	 */
	default boolean durable() {
		return SessionEventTypeRegistry.durableOf(getClass());
	}

	/**
	 * 事件归属的事件流维度（MAIN/AUDIO）。
	 * <p>
	 * 由 {@link SessionEventType} 注解驱动，{@link SessionEventTypeRegistry} 反射提供。 EventBus 据此把
	 * durable 事件路由到主事件存储或独立音频事件存储。
	 * </p>
	 * @return 事件流维度，默认 MAIN
	 */
	default EventStream stream() {
		return SessionEventTypeRegistry.streamOf(getClass());
	}

}
