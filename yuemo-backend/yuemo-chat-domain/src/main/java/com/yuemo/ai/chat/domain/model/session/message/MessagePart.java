package com.yuemo.ai.chat.domain.model.session.message;

import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * 用户输入消息的组成部分 sealed interface —— 4 种变体的 tagged union。
 * <p>
 * 前端输入框（contenteditable）序列化用户输入为 parts 数组发送到后端，每个 part 可能是：
 * <ul>
 * <li>{@link TextPart}：纯文本片段</li>
 * <li>{@link SkillPart}：用户选中的技能 chip（仅含 name + source 元数据，后端通过 SkillRegistry 取实际
 * content）</li>
 * <li>{@link CommandPart}：用户选中的命令 chip（当前版本前端拦截 /help，不发后端；预留扩展点）</li>
 * <li>{@link FilePart}：文件/目录引用 chip（仅含 kind + path 元数据，后端相对化为相对 cwd 路径后注入 prompt）</li>
 * </ul>
 * </p>
 *
 * <p>
 * <b>序列化策略</b>：{@link JsonTypeInfo} 声明 {@code "type"} 为类型判别字段， 各子类通过
 * {@link com.fasterxml.jackson.annotation.JsonTypeName @JsonTypeName} 引用下方常量声明自身类型名。 序列化时
 * Jackson 自动输出 {@code "type": "text"|"skill"|"command"|"file"}。
 * </p>
 *
 * <p>
 * <b>常量集中管理</b>：类型字符串作为接口编译期常量，注解和业务代码统一引用，消除硬编码。
 * </p>
 *
 * <p>
 * <b>类型判别</b>：Java 代码用 sealed interface 的 pattern matching switch 判别变体。
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type", visible = true)
public sealed interface MessagePart permits TextPart, SkillPart, CommandPart, FilePart {

	/** 文本片段 */
	String TEXT = "text";

	/** 技能 chip */
	String SKILL = "skill";

	/** 命令 chip */
	String COMMAND = "command";

	/** 文件/目录引用 chip */
	String FILE = "file";

	/** 目录引用 chip（FilePart kind 取值之一） */
	String DIRECTORY = "directory";

}
