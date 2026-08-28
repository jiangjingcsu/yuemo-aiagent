package com.yuemo.ai.chat.domain.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 权限模式枚举（会话级状态机）。
 *
 * <p>
 * 对齐 claude code 的 PermissionMode 概念，控制工具执行时的权限检查行为。 存储在 Session 聚合根中，作为会话级状态持久化到
 * session.json，跨请求保持。 与 Agent 的 permissions 规则协同：Agent permissions 定义"能用什么工具"，
 * PermissionMode 定义"工具调用时的权限检查行为"。
 * </p>
 *
 * <p>
 * 模式语义：
 * </p>
 * <ul>
 * <li>{@link #DEFAULT} - 默认模式：每个工具按 Agent permissions 规则 + 全局规则评估，命中 ASK 则弹询问</li>
 * <li>{@link #ACCEPT_EDITS} - 自动接受编辑：文件编辑类工具（Edit/Write）自动 allow，Bash 等副作用工具仍按规则评估</li>
 * <li>{@link #PLAN} - 计划模式：所有修改类工具（Edit/Write/Bash 等）直接 deny，仅允许只读工具。 通过 PlanEnter 工具或前端
 * API 进入，ExitPlanMode 工具退出</li>
 * <li>{@link #BYPASS_PERMISSIONS} - 跳过权限：所有工具自动 allow（bypass-immune
 * 敏感路径除外）。危险模式，需用户显式开启</li>
 * </ul>
 *
 * <p>
 * 与 PlanEnter/ExitPlanMode 机制的关系：PlanEnter 工具进入 plan 模式时设置 PermissionMode=PLAN 并保存
 * prePlanMode，ExitPlanMode 工具退出时恢复 prePlanMode。plan 模式下 PermissionGuard 拒绝所有非只读工具。
 * </p>
 *
 * <p>
 * bypass-immune 路径：即使在 BYPASS_PERMISSIONS 模式下，以下敏感路径仍会 ASK： .git/、.yuemoagent/、.env
 * 等敏感文件/目录。由 PermissionEvaluator 在评估时检查，确保安全兜底。
 * </p>
 */
public enum PermissionMode {

	DEFAULT("default", "默认模式，按规则评估"), ACCEPT_EDITS("accept_edits", "自动接受文件编辑"), PLAN("plan", "计划模式，仅只读"),
	BYPASS_PERMISSIONS("bypass_permissions", "跳过权限提示（危险）");

	private static final Map<String, PermissionMode> CODE_MAP = Arrays.stream(values())
		.collect(Collectors.toUnmodifiableMap(PermissionMode::code, Function.identity()));

	private final String code;

	private final String desc;

	PermissionMode(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	/** Jackson 序列化时输出 code 值 */
	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	/** 根据 code 反序列化查找，找不到则抛出 IllegalArgumentException */
	@JsonCreator
	public static PermissionMode fromCode(String code) {
		PermissionMode mode = CODE_MAP.get(code);
		if (mode == null) {
			throw new IllegalArgumentException("未知的权限模式 code: " + code);
		}
		return mode;
	}

}
