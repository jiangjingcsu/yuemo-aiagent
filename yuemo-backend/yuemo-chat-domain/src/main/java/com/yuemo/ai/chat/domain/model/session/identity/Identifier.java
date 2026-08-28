package com.yuemo.ai.chat.domain.model.session.identity;

/**
 * 标识符值对象统一契约。
 * <p>
 * 所有基于 branded string 的 ID 值对象实现此接口，统一 {@code value()} 访问器与 {@code toString()} 契约， 便于
 * Jackson 统一序列化（{@code @JsonValue}）、日志统一输出、以及模式匹配。
 * </p>
 * <p>
 * 实现类：{@link SessionId}、{@link TurnId}、{@link PromptMessageId}、{@link AssistantMessageId}、
 * {@link CompactionId}、{@link StepId}、{@link EventId}、{@link ReasoningId}、{@link TextId}、
 * {@link ToolCallId}、{@link AskId}、{@link SnapshotId}。
 * </p>
 * <p>
 * {@code WorkspaceId} 不实现此接口 —— 其内部为 {@code UUID}，语义与 branded string 不同，单独建模。
 * </p>
 * <p>
 * 前缀唯一性保证：子类在类加载时通过 {@link IdPrefixRegistry#register(IdDefinition)} 把自身
 * {@link IdDefinition}（前缀 + 类型名）注册到注册表，注册时做前缀全局唯一性校验——若两个子类声明了相同前缀，后者类加载阶段直接抛
 * {@link IllegalStateException}（对齐项目 AppError/ToolResultCode 的 static
 * 块唯一性校验约定）。前缀字面量仍由子类自身声明，避免"集中配置导致混用"与"各自配置无校验点"的两难。
 * </p>
 * <p>
 * 例外：{@link ToolCallId}、{@link AskId}、{@link SnapshotId} 不注册前缀、不做前缀校验——其值分别来自 LLM 返回的
 * tool_call.id、UUID 生成的询问 ID、UUID 生成的快照 ID， 格式不可控（不同模型前缀不同 / 无前缀），仅校验非空。
 * </p>
 */
public sealed interface Identifier permits SessionId, TurnId, PromptMessageId, AssistantMessageId, CompactionId, StepId,
		EventId, ReasoningId, TextId, ToolCallId, AskId, SnapshotId, AudioId {

	/** 返回 ID 的字符串形式（branded string，如 "ses_xxx"、"turn_xxx"） */
	String value();

}
