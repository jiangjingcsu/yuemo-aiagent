package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 工具内容块 sealed interface —— 2 种变体。
 * <p>
 * 工具执行过程中产生的内容，分为文本内容和文件内容。
 * </p>
 *
 * <p>
 * <b>序列化策略</b>：{@link JsonTypeInfo} 声明 {@code "type"} 为类型判别字段， 各子类通过
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "type": "text"|"file"}。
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
public sealed interface ToolContent permits ToolTextContent, ToolFileContent {

	/** 文本内容 */
	String TEXT = "text";

	/** 文件内容 */
	String FILE = "file";

}
