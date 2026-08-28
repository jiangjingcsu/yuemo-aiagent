package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 代码审查发现验证结论枚举。
 * <p>
 * 对齐 Claude Code ReportFindings 协议中的 verdict 字段，表示发现的验证可信度。 优先级从高到低：{@link #CONFIRMED}
 * &gt; {@link #SUSPICIOUS} &gt; {@link #REFUTED}， 由 {@link #priority()} 提供排序权重。
 * </p>
 */
public enum Verdict {

	CONFIRMED("confirmed", "已确认", 3), SUSPICIOUS("suspicious", "可疑", 2), REFUTED("refuted", "已反驳", 1);

	private static final Map<String, Verdict> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(Verdict::code, Function.identity()));

	private final String code;

	private final String desc;

	private final int priority;

	Verdict(String code, String desc, int priority) {
		this.code = code;
		this.desc = desc;
		this.priority = priority;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 排序权重：值越大优先级越高（CONFIRMED=3 &gt; SUSPICIOUS=2 &gt; REFUTED=1） */
	public int priority() {
		return priority;
	}

	@JsonCreator
	public static Verdict fromCode(String code) {
		Verdict verdict = CODE_MAP.get(code);
		if (verdict == null) {
			throw new IllegalArgumentException("未知的 Verdict 编码: " + code);
		}
		return verdict;
	}

}
