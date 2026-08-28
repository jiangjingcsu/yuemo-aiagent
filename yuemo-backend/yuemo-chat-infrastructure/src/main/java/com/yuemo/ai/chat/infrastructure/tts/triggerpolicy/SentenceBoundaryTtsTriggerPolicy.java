package com.yuemo.ai.chat.infrastructure.tts.triggerpolicy;

import java.util.Optional;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.session.TtsSegment;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;

/**
 * 智能句边界 TTS 触发策略 —— 只在「确定的」句子边界处分段，流式场景下对不确定边界挂起等待。
 * <p>
 * 对齐 LiveKit Agents / Pipecat 等主流 voice-agent 框架的分句范式：LLM 文本流式累积过程中，
 * 既要尽快在句子边界切段（降低首音延迟），又绝不能把数字、缩写、版本号等内部的点误当句号 （否则 "84.5%" 会被拆成 "84" 与 "5%"
 * 两段播放）。本策略的判定规则：
 * </p>
 *
 * <b>一、边界字符</b>：中英文句末标点（。！？!?；;\n…．）。ASCII 句点 {@code .} 不直接作边界， 走下方「点号分类」专门逻辑。
 *
 * <b>二、点号分类</b>（{@link #classifyDot}，流式下逐字符判定）：
 * <ol>
 * <li><b>省略号</b>：连续两个以上点（"..."）整体作为一个候选边界，不逐点切分</li>
 * <li><b>小数点</b>：点前后都是数字（84<i>.</i>5）→ 跳过，不是边界</li>
 * <li><b>不定态挂起</b>：点前是数字/字母且点后 buffer 已到头（"…84<i>.</i>"）→ 本轮不切， 等下一个 delta
 * 到达消歧（是小数点还是句号）；forceTrigger 时由尾部强制触发兜底</li>
 * <li><b>编号版本</b>：数字<i>.</i>字母（3<i>.</i>x）或字母<i>.</i>字母/数字（e<i>.</i>g 中段、Fig<i>.</i>5）→
 * 跳过</li>
 * <li><b>列表编号</b>：段首纯数字后跟点+空白（"1. 第一步"）→ 跳过，不是边界</li>
 * <li><b>缩写</b>：点前词命中常见缩写表（e.g. i.e. etc. vs. Dr. Mr. …）→ 跳过</li>
 * <li><b>英文句号</b>：其余情况（点后是空白/中文等）→ 候选边界</li>
 * </ol>
 *
 * <b>三、候选边界的收尾处理</b>（{@link #absorbTrailing}）：边界字符后紧跟的同类句末标点
 * （"！！！"）与闭合引号/括号（”。』」）等）吸附进段尾，避免下一段以引号开头。
 *
 * <b>四、短句合并</b>：候选边界处若未消费文本长度 &lt; {@code minLength}，不整体等待，
 * 而是<b>跳过该边界继续扫描下一个</b>（"好的。明白了。" 会作为一段整体切出）。 短句不单独成段可显著减少段数与段间停顿，播报更接近真人连续说话。
 *
 * <b>五、首段加速</b>：consumedOffset==0（step 的第一段）时使用更小的 {@link #FIRST_SEGMENT_MIN_LENGTH}
 * 阈值，让首个语义完整句尽早成段、降低首音延迟。
 *
 * <b>尾部强制触发</b>（{@link #forceTrigger}）：返回 consumedOffset 之后剩余的所有未消费文本
 * （非空时），作为最后一个分段。不定态挂起残留的句尾点由本方法兜底收口。
 *
 * @param minLength 常规段触发所需的最小未消费文本长度（字符数，&gt; 0）
 */
public record SentenceBoundaryTtsTriggerPolicy(int minLength) implements TtsTriggerPolicy {

	/**
	 * 默认常规段最小未消费文本长度：10 字。
	 * <p>
	 * 短句（"好的。""明白了。"）不单独成段，与后续句合并成段后一次合成播放。段数减少意味着 段间停顿减少、韵律更连贯；段变长造成的合成耗时增加，由
	 * ProviderBackedTtsRequester 的 段队列 + 令牌桶限速兜底（生产速度仍远快于播放速度）。
	 * </p>
	 */
	public static final int DEFAULT_MIN_LENGTH = 10;

	/**
	 * 首段最小未消费文本长度：6 字（consumedOffset==0 时生效）。
	 * <p>
	 * 首段用更小阈值让第一个语义完整句尽早成段，降低首音延迟；后续段回到 {@link #DEFAULT_MIN_LENGTH}。
	 * </p>
	 */
	public static final int FIRST_SEGMENT_MIN_LENGTH = 6;

	/** 句末标点集合（中英文句号/问号/叹号、分号、换行、省略号、全角句点） */
	private static final String SENTENCE_END_DELIMITERS = "。！？!?；;\n…．";

	/** 闭合引号/括号：句末标点后的这些字符吸附进段尾，避免下一段以引号开头 */
	private static final String CLOSING_QUOTES = "\"”』」）)】》〉";

	/**
	 * 常见缩写表（点前词原文，匹配忽略大小写）：这些词后的点不是句边界。 仅收录「几乎总是缩写」的词，避免误保普通句尾。
	 */
	private static final Set<String> ABBREVIATIONS = Set.of("e.g", "i.e", "etc", "vs", "cf", "Dr", "Mr", "Mrs", "Ms",
			"Prof", "Jr", "Sr", "St", "Inc", "Ltd", "Fig", "Eq", "approx", "Vol", "pp", "dept", "est");

	/** 点号分类结果 */
	private enum DotKind {

		/** 内部点（小数点/缩写/编号等）：跳过继续扫描 */
		SKIP,
		/** 不定态：点后 buffer 已到头，无法判定，挂起等待下一个字符 */
		PENDING,
		/** 省略号：连续点整体作为候选边界 */
		ELLIPSIS,
		/** 句号：候选边界 */
		BOUNDARY

	}

	/**
	 * 创建默认配置的策略实例（minLength=10）。
	 */
	public SentenceBoundaryTtsTriggerPolicy() {
		this(DEFAULT_MIN_LENGTH);
	}

	/**
	 * 紧凑构造器：校验 minLength 合法性。
	 * @param minLength 最小未消费文本长度，必须 &gt; 0
	 * @throws IllegalArgumentException minLength ≤ 0 时抛出
	 */
	public SentenceBoundaryTtsTriggerPolicy {
		if (minLength <= 0) {
			throw new IllegalArgumentException("minLength 必须大于 0: " + minLength);
		}
	}

	@Override
	public Optional<TtsSegment> shouldTrigger(String textBuffer, int consumedOffset) {
		// 边界保护：consumedOffset 越界时不触发（避免 substring 异常）
		if (consumedOffset < 0 || consumedOffset >= textBuffer.length()) {
			return Optional.empty();
		}
		// 首段（consumedOffset==0）用更小阈值加速首音
		int minLen = consumedOffset == 0 ? Math.min(FIRST_SEGMENT_MIN_LENGTH, minLength) : minLength;
		int len = textBuffer.length();
		int i = consumedOffset;
		while (i < len) {
			char c = textBuffer.charAt(i);
			if (isSentenceEnd(c)) {
				int end = absorbTrailing(textBuffer, i + 1);
				if (end - consumedOffset >= minLen) {
					return Optional.of(new TtsSegment(textBuffer.substring(consumedOffset, end), end));
				}
				// 短句合并：跳过此边界继续找下一个
				i = end;
				continue;
			}
			if (c == '.') {
				DotKind kind = classifyDot(textBuffer, consumedOffset, i);
				if (kind == DotKind.PENDING) {
					// 不定态挂起：等下一个 delta 消歧（小数点 or 句号）
					return Optional.empty();
				}
				if (kind == DotKind.SKIP) {
					i++;
					continue;
				}
				if (kind == DotKind.ELLIPSIS) {
					// 推进到连续点的最后一个
					while (i + 1 < len && textBuffer.charAt(i + 1) == '.') {
						i++;
					}
				}
				// BOUNDARY / ELLIPSIS：候选边界处理（吸附尾随标点/引号）
				int end = absorbTrailing(textBuffer, i + 1);
				if (end - consumedOffset >= minLen) {
					return Optional.of(new TtsSegment(textBuffer.substring(consumedOffset, end), end));
				}
				// 短句合并：跳过此边界继续找下一个
				i = end;
				continue;
			}
			i++;
		}
		return Optional.empty();
	}

	@Override
	public Optional<TtsSegment> forceTrigger(String textBuffer, int consumedOffset) {
		if (consumedOffset < 0 || consumedOffset >= textBuffer.length()) {
			return Optional.empty();
		}
		String remaining = textBuffer.substring(consumedOffset);
		if (remaining.isBlank()) {
			return Optional.empty();
		}
		return Optional.of(new TtsSegment(remaining, textBuffer.length()));
	}

	/** 是否句末标点（边界字符集内） */
	private static boolean isSentenceEnd(char c) {
		return SENTENCE_END_DELIMITERS.indexOf(c) >= 0;
	}

	/**
	 * 对位置 {@code dotIdx} 处的 ASCII 句点分类（流式不定态消歧的核心）。
	 * @param textBuffer 完整文本缓冲
	 * @param segStart 当前未消费段起点（用于列表编号判定）
	 * @param dotIdx 句点位置
	 */
	private static DotKind classifyDot(String textBuffer, int segStart, int dotIdx) {
		char prev = dotIdx > 0 ? textBuffer.charAt(dotIdx - 1) : '\0';
		boolean hasNext = dotIdx + 1 < textBuffer.length();
		char next = hasNext ? textBuffer.charAt(dotIdx + 1) : '\0';
		// 连续点：省略号
		if (next == '.') {
			return DotKind.ELLIPSIS;
		}
		if (isAsciiDigit(prev)) {
			if (hasNext && isAsciiDigit(next)) {
				return DotKind.SKIP; // 小数点：84.5
			}
			if (!hasNext) {
				return DotKind.PENDING; // "…84." 无法判定，等待消歧
			}
			if (isAsciiLetter(next)) {
				return DotKind.SKIP; // 编号版本式：3.x / 2.Beta
			}
			if (Character.isWhitespace(next) && isLeadingNumber(textBuffer, segStart, dotIdx)) {
				return DotKind.SKIP; // 列表编号："1. 第一步"
			}
			return DotKind.BOUNDARY; // 数字结尾英文句号："result is 42. Next…"
		}
		if (isAsciiLetter(prev)) {
			if (hasNext && (isAsciiLetter(next) || isAsciiDigit(next))) {
				return DotKind.SKIP; // 词中点：e.g 中段 / 域名 / Fig.5
			}
			if (!hasNext) {
				return DotKind.PENDING; // "…e.g." 还是 "…word."？等待消歧
			}
			if (isAbbreviationEnd(textBuffer, dotIdx)) {
				return DotKind.SKIP; // 缩写：e.g. vs. Dr.
			}
			return DotKind.BOUNDARY; // 英文句号
		}
		// 点前是中文/空白/标点：按候选边界处理（"好了." 或段首孤立点）
		return DotKind.BOUNDARY;
	}

	/**
	 * 列表编号判定：段首（跳过前导空白后）到 {@code dotIdx} 之间是否全为数字。 即形如 "1. xxx"、"12. xxx" 的行首编号，其点不是句边界。
	 */
	private static boolean isLeadingNumber(String textBuffer, int segStart, int dotIdx) {
		int j = segStart;
		while (j < dotIdx && Character.isWhitespace(textBuffer.charAt(j))) {
			j++;
		}
		if (j == dotIdx) {
			return false;
		}
		for (int k = j; k < dotIdx; k++) {
			if (!isAsciiDigit(textBuffer.charAt(k))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * 缩写判定：点前文本是否以缩写表中的词结尾（忽略大小写）。 额外要求缩写首字符前不是字母/数字，避免长单词尾部撞上缩写（如 "apple." 撞 "e."）。
	 */
	private static boolean isAbbreviationEnd(String textBuffer, int dotIdx) {
		for (String abbr : ABBREVIATIONS) {
			int start = dotIdx - abbr.length();
			if (start < 0) {
				continue;
			}
			if (!textBuffer.regionMatches(true, start, abbr, 0, abbr.length())) {
				continue;
			}
			if (start > 0) {
				char before = textBuffer.charAt(start - 1);
				if (isAsciiLetter(before) || isAsciiDigit(before)) {
					continue;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * 吸附候选边界后紧跟的同类句末标点（"！！！""。。"）与闭合引号/括号（"。"""）。 」"）， 返回吸附后的段尾位置。不吸附 ASCII 句点（可能是小数点，留给
	 * classifyDot 判定）。
	 */
	private static int absorbTrailing(String textBuffer, int from) {
		int end = from;
		while (end < textBuffer.length()) {
			char ch = textBuffer.charAt(end);
			if (isSentenceEnd(ch) || CLOSING_QUOTES.indexOf(ch) >= 0) {
				end++;
			}
			else {
				break;
			}
		}
		return end;
	}

	private static boolean isAsciiDigit(char c) {
		return c >= '0' && c <= '9';
	}

	private static boolean isAsciiLetter(char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
	}

}
