package com.yuemo.ai.chat.domain.model.session.message;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.yuemo.ai.chat.domain.model.session.identity.Identifier;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 会话消息 sealed interface -- 3 种变体的 tagged union。
 * <p>
 * 对齐 opencode packages/schema/src/session-message.ts 的 Message union。
 * 一条消息代表会话中的一个原子单元：用户输入、AI回复、上下文压缩。 消息由 SessionProjector 从事件流投影生成，或由 Repository 读取时重放生成。
 * </p>
 *
 * <p>
 * <b>序列化策略</b>：{@link JsonTypeInfo} 声明 {@code "type"} 为类型判别字段， 各子类通过
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "type": "user"|"assistant"|"compaction"}。
 * </p>
 *
 * <p>
 * <b>常量集中管理</b>：类型字符串作为接口编译期常量，注解和业务代码统一引用，消除硬编码。
 * </p>
 *
 * <p>
 * <b>前端契约</b>：前端 {@code session-message.ts} 定义 discriminated union，{@code type} 字段为必需字段，
 * {@code MessageItem.vue} 通过 {@code message.type === 'user'/'assistant'/'compaction'}
 * 选择渲染分支。
 * </p>
 *
 * <p>
 * <b>类型判别</b>：Java 代码用 sealed interface 的 pattern matching switch 判别变体，无需 {@code type()}
 * 方法。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true)
public sealed interface SessionMessage permits UserMessage, AssistantMessage, CompactionMessage {

	/** 用户消息 */
	String USER = "user";

	/** AI 回复消息 */
	String ASSISTANT = "assistant";

	/** 上下文压缩消息 */
	String COMPACTION = "compaction";

	/**
	 * 消息 ID（Identifier 父接口，具体子类按消息类型分别为 PromptMessageId/AssistantMessageId/CompactionId）
	 */
	Identifier id();

	/** 归属的 turn ID（"turn_" 前缀）。一个 turn = 一个用户消息 + AI 对该消息的所有回答 */
	TurnId turnId();

	/** 创建时间 */
	Instant createdAt();

}
