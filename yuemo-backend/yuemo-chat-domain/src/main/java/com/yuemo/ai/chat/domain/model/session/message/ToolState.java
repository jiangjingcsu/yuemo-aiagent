package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 工具调用状态 sealed interface —— 3 种变体。
 * <p>
 * 状态演进：running → completed | error。tool_use（input）和 tool_result（content/result）统一在状态中表达。
 * </p>
 *
 * <p>
 * <b>序列化策略</b>：{@link JsonTypeInfo} 声明 {@code "status"} 为类型判别字段， 各子类通过
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "status": "running"|"completed"|"error"}。
 * </p>
 *
 * <p>
 * <b>常量集中管理</b>：状态字符串作为接口编译期常量，注解和业务代码统一引用，消除硬编码。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "status", visible = true)
public sealed interface ToolState permits ToolStateRunning, ToolStateCompleted, ToolStateError {

	/** 运行中 */
	String RUNNING = "running";

	/** 已完成 */
	String COMPLETED = "completed";

	/** 失败 */
	String ERROR = "error";

}
