package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工作流脚本解析器（纯领域逻辑，零依赖）。
 * <p>
 * 对齐 Claude Code {@code engine/script.ts} 的职责：把一个工作流脚本解析为
 * {@code meta 字面量 + 函数体}。脚本的执行模型是 {@code new AsyncFunction(...)} 的函数体
 * —— 不是 ESM 模块、不转译 TypeScript，6 个 hook（agent/parallel/pipeline/phase/log/workflow）
 * 与 {@code args}/{@code budget} 在执行时以参数注入，脚本内直接引用。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类只做「结构与常见错误分类」，不做 meta 字面量的求值（domain 层零框架依赖，
 * 无 JS 引擎）。
 * </p>
 * <ul>
 * <li>定位 {@code export const meta = {...}}，括号匹配提取花括号内字面量文本，剥离出函数体</li>
 * <li>常见错误分类并给出可执行指引：行首 import、动态 import、多余的 export、meta 括号未闭合、
 * meta 非对象字面量</li>
 * </ul>
 * <p>
 * 函数体的 JS 语法正确性由 infra 层 GraalJS 的 {@code parse} 兜底校验，不在本层重复。
 * </p>
 *
 * <p>
 * 解析流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["parse(source)"] --> B{"定位 export const meta ="}
 *     B -- 未找到 --> C["返回 (metaLiteral=null, body=source)"]
 *     B -- 找到 --> D{"下一个非空白字符是 {"}
 *     D -- 否 --> E["抛: meta 必须是对象字面量"]
 *     D -- 是 --> F["括号匹配（处理字符串/转义/嵌套）"]
 *     F -- 括号未闭合 --> G["抛: meta 字面量的大括号未闭合"]
 *     F -- 闭合 --> H["提取字面量 + 剥离 meta 语句得到 body"]
 *     H --> I["assertScriptBody: 分类 import/export 错误"]
 *     I --> J["返回 (metaLiteral, body)"]
 * ```
 * @formatter:on
 */
public final class WorkflowScriptParser {

	/** 定位 meta 声明：{@code export const meta =} */
	private static final Pattern META_RE = Pattern.compile("export\\s+const\\s+meta\\s*=");

	/** 行首 import（ESM 特征）：脚本是函数体，import 不可用 */
	private static final Pattern IMPORT_STATEMENT_RE = Pattern.compile("^\\s*import\\b", Pattern.MULTILINE);

	/** 动态 import(...)：绕过 Date/Math 沙箱，破坏 resume 确定性 */
	private static final Pattern DYNAMIC_IMPORT_RE = Pattern.compile("\\bimport\\s*\\(", Pattern.MULTILINE);

	/** 行首 export（meta 已提取后仍出现的 export）：仅允许一个 export const meta */
	private static final Pattern EXPORT_STATEMENT_RE = Pattern.compile("^\\s*export\\b", Pattern.MULTILINE);

	/** 剥离 meta 语句时的尾随分号清理：吞掉 `;[ \t]*\n` */
	private static final Pattern TRAILING_SEMICOLON_RE = Pattern.compile("^[ \\t]*;[ \\t]*\\n");

	private WorkflowScriptParser() {
	}

	/**
	 * 解析工作流脚本：提取 meta 字面量与函数体，并做常见错误分类。
	 * @param source 原始脚本源码
	 * @return 解析产物（meta 字面量 + 函数体）
	 * @throws WorkflowScriptParseException 脚本结构不满足约定时抛出（消息可执行）
	 */
	public static WorkflowScript parse(String source) {
		ExtractedMeta extracted = extractMeta(source);
		assertScriptBody(extracted.body());
		return new WorkflowScript(extracted.metaLiteral(), extracted.body());
	}

	/**
	 * 定位并提取 meta 字面量，剥离 meta 语句得到函数体。
	 * @param source 原始脚本源码
	 * @return 提取结果（metaLiteral 可为 null = 无 meta 块）
	 */
	private static ExtractedMeta extractMeta(String source) {
		Matcher matcher = META_RE.matcher(source);
		if (!matcher.find()) {
			return new ExtractedMeta(null, source);
		}

		// 跳过 meta 声明后的空白，要求紧接着是对象字面量 {
		int i = matcher.end();
		while (i < source.length() && Character.isWhitespace(source.charAt(i))) {
			i++;
		}
		if (i >= source.length() || source.charAt(i) != '{') {
			throw new WorkflowScriptParseException("meta 必须是对象字面量 { ... }，实际 meta 声明后未出现 '{'");
		}

		// 括号匹配：正确处理字符串、转义与嵌套（对齐 Claude Code extractMeta）
		int depth = 0;
		int start = i;
		Character inString = null;
		for (; i < source.length(); i++) {
			char ch = source.charAt(i);
			if (inString != null) {
				if (ch == '\\') {
					i++; // 跳过被转义的字符
					continue;
				}
				if (ch == inString) {
					inString = null;
				}
				continue;
			}
			if (ch == '"' || ch == '\'' || ch == '`') {
				inString = ch;
				continue;
			}
			if (ch == '{') {
				depth++;
			}
			else if (ch == '}') {
				depth--;
				if (depth == 0) {
					i++;
					break;
				}
			}
		}
		if (depth != 0) {
			throw new WorkflowScriptParseException("meta 字面量的大括号未闭合");
		}

		// 字面量：meta 声明之后到配对的 } 之间的内容
		String metaLiteral = source.substring(start, i);

		// 剥离 meta 语句：保留 meta 声明之前的全部内容，吞掉语句后的 `;` 与空白行
		String tail = source.substring(i).replaceFirst("^[ \\t]*;[ \\t]*\\n", "\n");
		String body = source.substring(0, matcher.start()) + tail;
		return new ExtractedMeta(metaLiteral, body);
	}

	/**
	 * 常见错误分类（import / export），产生带修正指引的错误消息。
	 * <p>
	 * 否则这些错误会落到 GraalJS 的笼统语法错误，脚本作者/LLM 难以定位根因。
	 * </p>
	 * @param body 已剥离 meta 后的函数体
	 */
	private static void assertScriptBody(String body) {
		if (IMPORT_STATEMENT_RE.matcher(body).find()) {
			throw new WorkflowScriptParseException("工作流脚本是 new AsyncFunction(...) 的函数体（而非 ESM 模块），不支持 import 语句。"
					+ "agent / parallel / pipeline / phase / log / workflow / args / budget 已注入为参数，请直接使用。");
		}
		// 动态 import(...)：not anchored 到行首，能抓到 `await import(...)` / `return import(...)`；
		// 要求 import 后紧跟 (，避免误伤字符串字面量里的 "import"
		if (DYNAMIC_IMPORT_RE.matcher(body).find()) {
			throw new WorkflowScriptParseException(
					"工作流脚本禁止动态 import(...)：它会绕过 Date/Math 沙箱并破坏 resume 确定性。" + "外部依赖请通过 args 注入。");
		}
		if (EXPORT_STATEMENT_RE.matcher(body).find()) {
			throw new WorkflowScriptParseException("工作流脚本只允许一个 export const meta = {...}（已由解析器提取）。"
					+ "请移除其他 export / export default 语句，结果用顶层 return 返回。");
		}
	}

	/**
	 * meta 提取的中间结果。
	 *
	 * @param metaLiteral 花括号内字面量文本（无 meta 块时为 null）
	 * @param body 剥离后的函数体
	 */
	private record ExtractedMeta(String metaLiteral, String body) {

	}

}