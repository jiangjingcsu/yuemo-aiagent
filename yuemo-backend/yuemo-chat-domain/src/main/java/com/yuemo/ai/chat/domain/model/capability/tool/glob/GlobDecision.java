package com.yuemo.ai.chat.domain.model.capability.tool.glob;

import java.nio.file.Path;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * Glob 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link GlobToolPolicy#decide} 在领域校验通过后返回，{@code GlobToolExecutor} 消费
 * {@link SearchFiles} 子类型执行文件查找。
 * </p>
 *
 * <p>
 * <b>不携带 PathMatcher</b>：PathMatcher 是非 domain 类型（且不可序列化），Decision 只携带 rawPattern 字符串，由
 * executor 重新构造 PathMatcher。保持 domain 层纯净。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code rawPath}（LLM 原始输入路径字符串）与 {@code rawPattern}，供执行器构造错误消息 与
 * {@code GlobOutput} 时使用，无需回溯 {@code ToolCallRequest}。
 * </p>
 */
public sealed interface GlobDecision extends Decision permits GlobDecision.SearchFiles {

	/**
	 * LLM 原始输入的 glob 模式字符串（用于错误消息与结构化输出）。
	 * @return 原始 pattern 字符串
	 */
	String rawPattern();

	/**
	 * LLM 原始输入的搜索路径字符串（用于错误消息；可能为 null/空白，表示默认 cwd）。
	 * @return 原始 path 字符串
	 */
	String rawPath();

	/**
	 * 文件查找决策。
	 *
	 * @param cwd 项目根目录（输出路径基准，结果相对此目录）
	 * @param searchRoot 搜索根目录（遍历起点，也是 glob 匹配基准；已通过路径安全校验）
	 * @param rawPattern LLM 原始输入的 glob 模式字符串（错误消息与结构化输出用）
	 * @param rawPath LLM 原始输入的搜索路径字符串（错误消息用；可能为 null/空白）
	 * @param limit 最大返回结果数（已归一化为 ≥1 或 {@link Integer#MAX_VALUE}）
	 */
	record SearchFiles(Path cwd, Path searchRoot, String rawPattern, String rawPath,
			int limit) implements GlobDecision {
	}

}
