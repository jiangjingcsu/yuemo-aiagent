package com.yuemo.ai.chat.domain.model.capability.tool.filewrite;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * FileWrite 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link FileWriteToolPolicy#decide} 在领域校验通过后返回，{@code FileWriteToolExecutor} 消费
 * {@link WriteFile} 子类型执行覆盖写入。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：FileWrite 仅有单一执行路径（覆盖写），单 record 子类型即可。 保留 sealed + permits 形态与
 * FileRead 风格统一，未来若新增分支（如追加写）扩展 permits 即可。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code rawFilePath}（LLM 原始输入路径字符串），供执行器构造错误消息 与 {@code WriteOutput}
 * 时使用，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface FileWriteDecision extends Decision permits FileWriteDecision.WriteFile {

	/**
	 * LLM 原始输入的文件路径字符串（未解析的相对/绝对路径，用于错误消息与结构化输出）。
	 * @return 原始路径字符串
	 */
	String rawFilePath();

	/**
	 * 覆盖写文件决策。
	 *
	 * @param path 已通过路径安全校验的绝对路径
	 * @param rawFilePath LLM 原始输入的路径字符串（错误消息与结构化输出用）
	 * @param content 文件内容（非 null，已通过领域校验）
	 */
	record WriteFile(Path path, String rawFilePath, String content) implements FileWriteDecision {
	}

}
