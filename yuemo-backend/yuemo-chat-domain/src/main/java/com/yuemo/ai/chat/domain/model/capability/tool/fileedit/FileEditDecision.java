package com.yuemo.ai.chat.domain.model.capability.tool.fileedit;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * FileEdit 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link FileEditToolPolicy#decide} 在领域校验通过后返回，{@code FileEditToolExecutor} 消费
 * {@link EditFile} 子类型执行精确替换。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：FileEdit 仅有单一执行路径（精确替换），单 record 子类型即可。 保留 sealed + permits 形态与
 * FileRead 风格统一，未来若新增分支扩展 permits 即可。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code rawFilePath}（LLM 原始输入路径字符串），供执行器构造错误消息 与 {@code EditOutput}
 * 时使用，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface FileEditDecision extends Decision permits FileEditDecision.EditFile {

	/**
	 * LLM 原始输入的文件路径字符串（未解析的相对/绝对路径，用于错误消息与结构化输出）。
	 * @return 原始路径字符串
	 */
	String rawFilePath();

	/**
	 * 精确替换文件决策。
	 *
	 * @param path 已通过路径安全校验的绝对路径
	 * @param rawFilePath LLM 原始输入的路径字符串（错误消息与结构化输出用）
	 * @param oldStr 要替换的精确文本（非空，已通过领域校验）
	 * @param newStr 替换后的文本（与 oldStr 不同，已通过领域校验）
	 * @param replaceAll 是否替换所有匹配（已归一化为 boolean，非 null）
	 */
	record EditFile(Path path, String rawFilePath, String oldStr, String newStr,
			boolean replaceAll) implements FileEditDecision {
	}

}
