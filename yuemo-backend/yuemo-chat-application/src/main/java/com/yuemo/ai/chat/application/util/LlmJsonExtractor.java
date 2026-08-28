package com.yuemo.ai.chat.application.util;

/**
 * LLM 结构化输出解析工具 —— 从 LLM 原始输出中提取 JSON 文本（对象或数组）。
 * <p>
 * LLM 即使被要求「只输出 JSON」，仍常把结果包在 {@code ```json ... ```} 代码围栏中或夹在自然语言前后。 这类输出属于外部不可信输入，直接
 * {@code readTree} 会因首个字符是反引号而解析失败（典型报错 {@code Unexpected character ('`')}），必须先清洗再交给
 * Jackson 解析。
 * </p>
 * <p>
 * ponytail: 采用「剥离代码围栏 + 截取首个顶层花括号/方括号区间」的轻量启发式，不做完整括号配对扫描。 若未来 LLM 在 JSON
 * 之后追加含右括号的说明文字导致截取偏长，可升级为栈式括号配对扫描。
 * </p>
 */
public final class LlmJsonExtractor {

	private LlmJsonExtractor() {
	}

	/**
	 * 从 LLM 原始输出提取 JSON 文本；raw 为 null 时返回 null，找不到 JSON 结构时原样返回（由调用方兜底）。
	 */
	public static String extract(String raw) {
		if (raw == null) {
			return null;
		}
		String s = raw.strip();
		// 剥离 markdown 代码围栏：```json ... ``` 或 ``` ... ```
		if (s.startsWith("```")) {
			int firstNewline = s.indexOf('\n');
			int fenceEnd = s.lastIndexOf("```");
			if (firstNewline >= 0 && fenceEnd > firstNewline) {
				s = s.substring(firstNewline + 1, fenceEnd).strip();
			}
		}
		// 兜底：截取首个 { 或 [ 到与之匹配的末尾 } 或 ] 的区间，容忍围栏外的说明性文字
		int start = firstIndexOf(s, '{', '[');
		if (start >= 0) {
			char open = s.charAt(start);
			int end = s.lastIndexOf(open == '{' ? '}' : ']');
			if (end > start) {
				return s.substring(start, end + 1);
			}
		}
		return s;
	}

	/** 返回 a 与 b 中先出现者的下标；两者均不存在返回 -1 */
	private static int firstIndexOf(String s, char a, char b) {
		int ia = s.indexOf(a);
		int ib = s.indexOf(b);
		if (ia < 0) {
			return ib;
		}
		return ib < 0 ? ia : Math.min(ia, ib);
	}

}
