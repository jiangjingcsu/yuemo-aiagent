package com.yuemo.ai.chat.domain.model.capability.tool.grep;

import java.nio.file.Path;
import java.util.regex.Pattern;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * Grep 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link GrepToolPolicy#decide} 在领域校验通过后返回，{@code GrepToolExecutor} 消费
 * {@link SearchContent} 子类型执行内容搜索。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：Grep 仅有单一执行路径（内容搜索），单 record 子类型即可。 保留 sealed + permits 形态与其他工具风格统一。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：携带 {@code cwd}（会话工作目录，输出路径的相对化基准）、{@code searchRoot}（已解析的搜索根目录）、
 * {@code rawPattern}（LLM 原始输入正则字符串） 与原始 {@link GrepInput}（executor 从中读取
 * type/glob/output_mode 等其余参数）。 执行器无需回溯 {@code ToolCallRequest}， 也无需重复路径解析与参数校验。
 * </p>
 *
 * <p>
 * <b>双基准设计</b>（对齐 Glob 工具）：遍历/跳过目录判断基于 searchRoot（搜索语义）， 输出路径基于 cwd（LLM 拿到即可直接用于
 * read/edit 工具，避免「相对 searchRoot」的基准漂移导致 LLM 照抄出不可解析路径）。
 * </p>
 *
 * <p>
 * <b>不携带 Pattern</b>：{@link Pattern} 是非 domain 类型，且编译失败时需要返回带语法错误信息的 Reject，故 Pattern 编译放
 * executor。Decision 只携带 rawPattern 字符串。
 * </p>
 */
public sealed interface GrepDecision extends Decision permits GrepDecision.SearchContent {

	/**
	 * LLM 原始输入的正则表达式字符串（用于错误消息与结构化输出）。
	 * @return 原始 pattern 字符串
	 */
	String rawPattern();

	/**
	 * 内容搜索决策。
	 *
	 * @param cwd 会话工作目录（输出路径的相对化基准）
	 * @param searchRoot 已通过路径安全校验的搜索根目录
	 * @param rawPattern LLM 原始输入的正则字符串（错误消息与结构化输出用）
	 * @param input 原始输入参数（executor 从中读取
	 * type/glob/output_mode/-A/-B/-C/-i/-n/-o/head_limit/offset/multiline 等）
	 */
	record SearchContent(Path cwd, Path searchRoot, String rawPattern, GrepInput input) implements GrepDecision {
	}

}
