package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * Assistant 消息内容块 sealed interface —— 3 种变体的 tagged union。
 * <p>
 * 一条 AssistantMessage 的 content 数组可混合三种 part： 文本段、推理段、工具调用。 TTS
 * 音频分段不再作为消息内容块投影（音频播放由独立音频事件流驱动，见设计文档 七）。
 * </p>
 *
 * <p>
 * <b>序列化策略</b>：{@link JsonTypeInfo} 声明 {@code "type"} 为类型判别字段， 各子类通过
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "type": "text"|"reasoning"|"tool"}。
 * </p>
 *
 * <p>
 * <b>常量集中管理</b>：类型字符串作为接口编译期常量，注解和业务代码统一引用，消除硬编码。
 * </p>
 *
 * <p>
 * <b>类型判别</b>：Java 代码用 sealed interface 的 pattern matching switch 判别变体，无需 {@code type()}
 * 方法。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true)
public sealed interface AssistantContent permits AssistantText, AssistantReasoning, AssistantTool {

	/** 文本片段 */
	String TEXT = "text";

	/** 推理片段 */
	String REASONING = "reasoning";

	/** 工具调用 */
	String TOOL = "tool";

}
