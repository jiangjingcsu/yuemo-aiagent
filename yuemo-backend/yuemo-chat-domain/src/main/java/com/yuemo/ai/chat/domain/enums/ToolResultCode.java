package com.yuemo.ai.chat.domain.enums;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 工具执行结果码 —— ToolFailed 事件 error.code 字段类型，承载失败原因。
 *
 * <p>
 * 消费者：LLM（回流上下文做决策） + 前端（根据 code 渲染文案）。 场景：工具调用成功/失败的结果码。
 * </p>
 *
 * <p>
 * <b>无 httpStatus</b> —— 工具结果只通过 SSE 事件流，不直接返回 HTTP。与 {@link TransportError} 和
 * {@link AppError} 区分：工具结果是「LLM 视角的执行结果」，不是「应用异常」。
 * </p>
 *
 * <p>
 * <b>判断成功/失败</b>：通过 {@code code == SUCCESS} 判别。其他 code 均为失败原因，无需 null 判断。
 * </p>
 *
 * <p>
 * <b>唯一性校验</b>：static 块在类加载时严格校验 code 唯一，重复立即抛 {@link IllegalStateException}（快速失败）。
 * </p>
 */
public enum ToolResultCode implements ErrorDescriptor {

	/** 工具执行成功 */
	SUCCESS("tool_success", "工具执行成功", false),

	/** 工具权限被拒绝（PermissionGuard 返回 Deny） */
	PERMISSION_DENIED("tool_permission_denied", "权限拒绝", false),

	/** 工具执行失败（普通异常兜底） */
	EXECUTION_FAILED("tool_execution_failed", "工具执行失败", false),

	/** turn 终结时强制闭合未完成工具（由 SessionProjector.truncateRunningTools 使用） */
	TRUNCATED_BY_TURN_END("tool_truncated_by_turn_end", "turn 终结时工具未完成", false),

	/**
	 * LLM 输出被 max_tokens 截断导致 tool call arguments 不完整（由 CompactingToolCallingAdvisor 检测）
	 */
	LLM_OUTPUT_TRUNCATED("tool_truncated_by_length", "LLM 输出截断导致工具调用不完整", false),

	;

	private static final Map<String, ToolResultCode> CODE_MAP;

	static {
		Map<String, ToolResultCode> map = new HashMap<>();
		for (ToolResultCode ec : values()) {
			ToolResultCode existing = map.put(ec.code(), ec);
			if (existing != null) {
				throw new IllegalStateException("ToolResultCode code 重复: '" + ec.code() + "' 同时被 " + existing.name()
						+ " 和 " + ec.name() + " 使用");
			}
		}
		CODE_MAP = Collections.unmodifiableMap(map);
	}

	private final String code;

	private final String messageTemplate;

	private final boolean retryable;

	ToolResultCode(String code, String messageTemplate, boolean retryable) {
		this.code = code;
		this.messageTemplate = messageTemplate;
		this.retryable = retryable;
	}

	@Override
	@JsonValue
	public String code() {
		return code;
	}

	@Override
	public String messageTemplate() {
		return messageTemplate;
	}

	@Override
	public boolean retryable() {
		return retryable;
	}

	@JsonCreator
	public static ToolResultCode fromCode(String code) {
		ToolResultCode ec = CODE_MAP.get(code);
		if (ec == null) {
			throw new IllegalArgumentException("未知的 ToolResultCode 编码: " + code);
		}
		return ec;
	}

	/**
	 * 启动期自检：暴露所有已注册的 code 供测试或诊断使用。
	 * <p>
	 * ponytail: 仅用于 {@code ToolResultCodeTest} 验证唯一性时的辅助读取，运行时无业务调用方。
	 * </p>
	 */
	public static Map<String, ToolResultCode> codeMap() {
		return CODE_MAP;
	}

}
