package com.yuemo.ai.chat.domain.model.capability.tool.fileread;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * FileRead 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link FileReadToolPolicy#decide} 在领域校验通过后返回，{@code FileReadToolExecutor} 通过
 * {@code switch} 穷尽匹配三种决策类型，分别执行文本读取、PDF 解析、图片元信息返回。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：permits 三个固定子类型，新增文件类型（如未来支持 Office 文档）需修改本接口的 permits 列表。 FileRead
 * 的文件类型分流稳定（文本/PDF/图片），sealed 带来的编译期穷尽检查收益大于开闭原则的让步。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：每个子类型都携带 {@code rawFilePath}（LLM 原始输入的路径字符串），供执行器构造错误消息 与
 * {@code ReadOutput} 时使用，无需回溯 {@code ToolCallRequest}。执行器拿到的 Decision 即为完整执行契约。
 * </p>
 */
public sealed interface FileReadDecision extends Decision
		permits FileReadDecision.ReadText, FileReadDecision.ReadPdf, FileReadDecision.ReadImage {

	/**
	 * LLM 原始输入的文件路径字符串（未解析的相对/绝对路径，用于错误消息与结构化输出）。
	 * @return 原始路径字符串
	 */
	String rawFilePath();

	/**
	 * 读取文本文件决策。
	 *
	 * @param path 已通过路径安全校验的绝对路径
	 * @param rawFilePath LLM 原始输入的路径字符串（错误消息与结构化输出用）
	 * @param offset 起始行偏移量（null 表示 0）
	 * @param limit 读取行数（null 表示用配置默认值 maxLines）
	 */
	record ReadText(Path path, String rawFilePath, Integer offset, Integer limit) implements FileReadDecision {
	}

	/**
	 * 读取 PDF 文件决策。
	 *
	 * @param path 已通过路径安全校验的绝对路径
	 * @param rawFilePath LLM 原始输入的路径字符串（错误消息与结构化输出用）
	 * @param pages 页码范围（如 "1-5"、"3"、"10-20"），null/空白表示读前 maxPages 页
	 */
	record ReadPdf(Path path, String rawFilePath, String pages) implements FileReadDecision {
	}

	/**
	 * 读取图片文件决策（仅返回元信息，不读取内容）。
	 *
	 * @param path 已通过路径安全校验的绝对路径
	 * @param rawFilePath LLM 原始输入的路径字符串（结构化输出用）
	 */
	record ReadImage(Path path, String rawFilePath) implements FileReadDecision {
	}

}
