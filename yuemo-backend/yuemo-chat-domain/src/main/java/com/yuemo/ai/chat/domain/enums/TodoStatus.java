package com.yuemo.ai.chat.domain.enums;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Todo 任务状态枚举。
 * <p>
 * 对标 Claude Code / opencode 的 TodoWrite 工具状态机。状态流转规则：
 * </p>
 * <ul>
 * <li>{@link #PENDING} - 未开始：任务已创建但尚未启动</li>
 * <li>{@link #IN_PROGRESS} - 进行中：正在执行（同时只能有一个任务处于此状态）</li>
 * <li>{@link #COMPLETED} - 已完成：任务执行成功</li>
 * <li>{@link #CANCELLED} - 已取消：任务不再需要</li>
 * </ul>
 *
 * <p>
 * <b>核心约束</b>：同时只能有一个 {@link #IN_PROGRESS} 任务， 强制 LLM 一次只专注一件事，避免"同时在做 5 件事实际一件没做完"的虚假进度。
 * </p>
 */
public enum TodoStatus {

	PENDING("pending", "未开始", "[ ]"), IN_PROGRESS("in_progress", "进行中", "[>]"), COMPLETED("completed", "已完成", "[x]"),
	CANCELLED("cancelled", "已取消", "[-]");

	private static final Map<String, TodoStatus> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(TodoStatus::code, Function.identity()));

	private final String code;

	private final String desc;

	/** 渲染图标（用于 TodoWriteTool 输出文本展示） */
	private final String icon;

	TodoStatus(String code, String desc, String icon) {
		this.code = code;
		this.desc = desc;
		this.icon = icon;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	public String icon() {
		return icon;
	}

	@JsonCreator
	public static TodoStatus fromCode(String code) {
		TodoStatus status = CODE_MAP.get(code);
		if (status == null) {
			throw new IllegalArgumentException("未知的 TodoStatus 编码: " + code);
		}
		return status;
	}

}
