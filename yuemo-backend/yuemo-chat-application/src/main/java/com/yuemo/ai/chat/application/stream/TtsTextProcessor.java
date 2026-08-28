package com.yuemo.ai.chat.application.stream;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * 可播报文本处理器 —— 从 TTS 截取的原始 LLM 文本片段中提取可语音播报的纯文本。
 * <p>
 * LLM 流式输出会包含 Markdown 代码块、行内代码、URL、LaTeX 公式、HTML 标签、emoji 等不可播报内容， 若一个 TTS 分段只剩这些内容，直接发给
 * provider 会触发「空文本/无可播报内容」错误。本处理器在 {@link MessageStreamHandler#triggerTtsSegment}
 * 发起合成前，将这些非播报内容剥离，仅保留可播报文本。
 * </p>
 * <p>
 * <b>使用约定</b>：{@link #extractSpeakableText} 返回空串表示该片段无可播报内容，调用方应优雅跳过 （不产
 * {@code AudioStarted}、不合成、不报错），TTS 本就是降级功能。
 * </p>
 * <p>
 * <b>净化规则</b>：
 * </p>
 * <ul>
 * <li>fenced 代码块（```...```）：整段剥离（朗读代码无意义）</li>
 * <li>行内代码（`...`）：去反引号保留内部文本（如 `01-` -> 01-），与 N.E.K.O/md2speech 等开源项目对齐</li>
 * <li>Markdown 链接（[text](url)）：保留链接文本，丢弃 URL</li>
 * <li>LaTeX 公式（$$...$$、$...$、\(...\)、\[...\]）：整段剥离</li>
 * <li>HTML 标签（&lt;...&gt;）与 URL（https?://...）：整段剥离</li>
 * <li>emoji 与其他符号（{@code \p{So}}、代理区 {@code \p{Cs}}）：剥离</li>
 * <li>Markdown 结构标记：标题（#）、加粗/删除线（**、__、~~）、引用（&gt;）、列表（- + 数字.）、表格分隔符（|）、水平线（---）</li>
 * <li>折叠连续空白为单个空格</li>
 * </ul>
 * <p>
 * <b>TN 文本规范化</b>（{@link #normalizeForSpeech}，在 URL 剥离后、emoji 剥离前执行）：把符号转成 「读法文本」。本层是
 * <b>冻结的薄兜底层</b>，不是完整 TN 方案 —— 完整 TN 依赖 TTS 引擎内置文本前端（CosyVoice v2+ / Qwen-TTS / Azure
 * 均自带数字/百分比/货币的 TN 能力），本层只兜两类场景：弱引擎（本地系统语音等无 TN 能力）的常见符号读法，以及用户实测听到错读后针对性补充的规则。
 * </p>
 * <p>
 * <b>维护策略（冻结）</b>：不做预防性枚举。Unicode 符号长尾数千个且读法语境相关（{@code -} 是减号还是连字符、 {@code /}
 * 是除号还是「或」），枚举永远追不完；未列出的符号由 {@code \p{So}} 剥离默认兜底（宁可不读也不读错）， 主读法交给引擎 TN。当前冻结规则集：
 * </p>
 * <ul>
 * <li>百分号前置：84.5% -&gt; 百分之84.5</li>
 * <li>千分位合并：1,000,000 -&gt; 1000000（防误读「逗号」）</li>
 * <li>货币符号：$5 -&gt; 5美元、￥5 -&gt; 5元（后已跟「元」则不转）</li>
 * <li>温度/度数：26℃ / 26°C -&gt; 26摄氏度、45° -&gt; 45度</li>
 * <li>比较/数学符号：≥ ≤ ≈ ≠ × ÷ ± &gt; &lt; &amp; -&gt; 大于等于/小于等于/约等于/不等于/乘/除/正负/大于/小于/和</li>
 * <li>箭头：→ / -&gt; / =&gt; -&gt; 变为</li>
 * <li>数字范围波浪：5~10 -&gt; 5到10</li>
 * <li>阿拉伯数字保留原样（数字读法交给引擎——变调/量词规则复杂，自行汉字化是深坑）</li>
 * </ul>
 * <p>
 * ponytail: 天花板——正则无法百分百还原所有 Markdown 变体，但足以覆盖「整段只剩非播报内容」的常见场景； 后续如需更精确可引入 Markdown 解析库（如
 * commonmark）。
 * </p>
 *
 * @author yuemo
 */
@Component
public class TtsTextProcessor {

	/** fenced 代码块：```...```（跨行） */
	private static final Pattern FENCED_CODE = Pattern.compile("(?s)```.*?```");

	/** 行内代码：`...` -> 保留内部文本（去反引号），如 `01-` -> 01- */
	private static final Pattern INLINE_CODE = Pattern.compile("`([^`]*)`");

	/** Markdown 链接：[text](url) -> 保留 text，丢弃 URL */
	private static final Pattern MD_LINK = Pattern.compile("\\[([^]]*)]\\([^)]*\\)");

	/** Markdown 图片：![alt](url) -> 整段丢弃（alt 文本通常无播报价值） */
	private static final Pattern MD_IMAGE = Pattern.compile("!\\[[^]]*]\\([^)]*\\)");

	/** LaTeX 块公式：$$...$$ */
	private static final Pattern LATEX_BLOCK = Pattern.compile("\\$\\$.*?\\$\\$");

	/** LaTeX 行内公式：$...$（内部无空白，避免误伤货币符号等） */
	private static final Pattern LATEX_INLINE = Pattern.compile("\\$[^$\\s]+\\$");

	/** LaTeX 圆括号定界：\(...\) */
	private static final Pattern LATEX_PAREN = Pattern.compile("\\\\\\(.*?\\\\\\)");

	/** LaTeX 方括号定界：\[...\] */
	private static final Pattern LATEX_BRACKET = Pattern.compile("\\\\\\[.*?\\\\\\]");

	/** HTML 标签：<...> */
	private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");

	/** URL：https?://后跟非空白字符 */
	private static final Pattern URL = Pattern.compile("https?://\\S+");

	/** emoji 与其他符号（\p{So}）+ 代理区（\p{Cs}，覆盖 emoji 高位代理码点） */
	private static final Pattern EMOJI = Pattern.compile("[\\p{So}\\p{Cs}]");

	/** Markdown 加粗/删除线标记：**、__、~~（保留单字符 * 与 _，避免误伤 a_b、2*3） */
	private static final Pattern STRONG_MARK = Pattern.compile("\\*\\*|__|~~");

	/** Markdown 标题：# 开头 */
	private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6}\\s*");

	/** Markdown 引用：> 开头 */
	private static final Pattern BLOCKQUOTE = Pattern.compile("(?m)^\\s*>\\s*");

	/** Markdown 列表项：-、+、*、数字. 开头 */
	private static final Pattern LIST_MARK = Pattern.compile("(?m)^\\s*(?:[-*+]|\\d+\\.)\\s+");

	/** Markdown 表格分隔符：| */
	private static final Pattern TABLE_PIPE = Pattern.compile("\\|");

	/** Markdown 水平线：---、***、___ */
	private static final Pattern HORIZONTAL_RULE = Pattern.compile("(?m)^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$");

	/** 连续空白 */
	private static final Pattern WHITESPACE = Pattern.compile("\\s+");

	// ===== TN 文本规范化规则（normalizeForSpeech）=====

	/** 千分位分隔：1,000,000 -> 1000000（lookahead 保证是标准三位分组，避免误伤 "1,23" 等） */
	private static final Pattern TN_THOUSANDS = Pattern.compile("(\\d),(?=\\d{3}(?:\\D|$))");

	/** 百分号前置：84.5% -> 百分之84.5（全角％同） */
	private static final Pattern TN_PERCENT = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*[%％]");

	/** 数字范围波浪：5~10 -> 5到10（仅数字之间，避免误伤技术文本中的波浪号） */
	private static final Pattern TN_RANGE = Pattern.compile("(\\d)\\s*[~～]\\s*(\\d)");

	/** 美元：$5 -> 5美元（后已跟「元」则不转，避免「5美元 元」） */
	private static final Pattern TN_DOLLAR = Pattern.compile("[$＄]\\s*(\\d[\\d,]*(?:\\.\\d+)?)(?!\\s*元)");

	/** 人民币：￥5 -> 5元（后已跟「元」则不转） */
	private static final Pattern TN_RMB = Pattern.compile("[￥¥]\\s*(\\d[\\d,]*(?:\\.\\d+)?)(?!\\s*元)");

	/** 摄氏度组合：°C -> 摄氏度（需先于度数符号处理） */
	private static final Pattern TN_CELSIUS = Pattern.compile("°\\s*[Cc]");

	/** 华氏度组合：°F -> 华氏度 */
	private static final Pattern TN_FAHRENHEIT = Pattern.compile("°\\s*[Ff]");

	/** 度数符号：45° -> 45度（°C/°F 已被上面规则消费） */
	private static final Pattern TN_DEGREE = Pattern.compile("(\\d)\\s*°");

	/** 箭头：-> 、--> 、=> 、⇒ 、→ -> 变为（需先于单字符 > < 替换，避免 "->" 变 "-大于"） */
	private static final Pattern TN_ARROW = Pattern.compile("(?:-{1,2}>|=>|⇒|→)");

	/**
	 * 从原始文本片段中提取可播报文本。
	 * @param rawText 策略截取的原始 LLM 文本片段（允许 null 或空白）
	 * @return 净化后的可播报文本；无可播报内容时返回空串
	 */
	public String extractSpeakableText(String rawText) {
		if (rawText == null || rawText.isBlank()) {
			return "";
		}
		String s = rawText;
		s = FENCED_CODE.matcher(s).replaceAll(" ");
		// 行内代码：去反引号保留内部文本（$1），如 `01-` -> 01-
		s = INLINE_CODE.matcher(s).replaceAll("$1");
		// 图片整段丢弃（优先于链接，避免 ![alt](url) 被 MD_LINK 误匹配）
		s = MD_IMAGE.matcher(s).replaceAll(" ");
		// 链接：保留文本（$1），丢弃 URL
		s = MD_LINK.matcher(s).replaceAll("$1");
		s = LATEX_BLOCK.matcher(s).replaceAll(" ");
		s = LATEX_INLINE.matcher(s).replaceAll(" ");
		s = LATEX_PAREN.matcher(s).replaceAll(" ");
		s = LATEX_BRACKET.matcher(s).replaceAll(" ");
		s = HTML_TAG.matcher(s).replaceAll(" ");
		s = URL.matcher(s).replaceAll(" ");
		// TN 文本规范化：符号转读法。必须在 emoji 剥离前执行（℃/℉ 属于 \p{So}，先转读才不会被当符号剥掉）
		s = normalizeForSpeech(s);
		s = EMOJI.matcher(s).replaceAll(" ");
		// 加粗/删除线标记（**、__、~~）直接删除不留空格，避免 "这是**重点**内容" 变成 "这是 重点 内容"
		s = STRONG_MARK.matcher(s).replaceAll("");
		s = HEADING.matcher(s).replaceAll(" ");
		s = BLOCKQUOTE.matcher(s).replaceAll(" ");
		s = LIST_MARK.matcher(s).replaceAll(" ");
		s = TABLE_PIPE.matcher(s).replaceAll(" ");
		s = HORIZONTAL_RULE.matcher(s).replaceAll(" ");
		s = WHITESPACE.matcher(s).replaceAll(" ");
		return s.trim();
	}

	/**
	 * TN 文本规范化：把符号转成「读法文本」后再交给 TTS 引擎。
	 * <p>
	 * 规则细节见类注释「TN 文本规范化」小节。执行顺序有依赖：千分位先于货币（$1,000 内的逗号先合并）、 °C/°F 先于度数符号（避免 "45°C" 先变成
	 * "45度C"）、箭头先于单字符比较符（避免 "->" 变 "-大于"）。
	 * </p>
	 * @param s 已剥离不可播报内容的文本
	 * @return 符号转读法后的文本
	 */
	private String normalizeForSpeech(String s) {
		s = TN_THOUSANDS.matcher(s).replaceAll("$1");
		s = TN_PERCENT.matcher(s).replaceAll("百分之$1");
		s = TN_RANGE.matcher(s).replaceAll("$1到$2");
		s = TN_DOLLAR.matcher(s).replaceAll("$1美元");
		s = TN_RMB.matcher(s).replaceAll("$1元");
		s = TN_ARROW.matcher(s).replaceAll("变为");
		s = TN_CELSIUS.matcher(s).replaceAll("摄氏度");
		s = TN_FAHRENHEIT.matcher(s).replaceAll("华氏度");
		s = TN_DEGREE.matcher(s).replaceAll("$1度");
		// 字面符号转读（箭头已处理，此处的 > < 为比较符）
		s = s.replace("℃", "摄氏度").replace("℉", "华氏度");
		s = s.replace("≥", "大于等于").replace("≤", "小于等于");
		s = s.replace("≈", "约等于").replace("≠", "不等于");
		s = s.replace("×", "乘").replace("÷", "除").replace("±", "正负");
		s = s.replace("&", "和").replace(">", "大于").replace("<", "小于");
		return s;
	}

}