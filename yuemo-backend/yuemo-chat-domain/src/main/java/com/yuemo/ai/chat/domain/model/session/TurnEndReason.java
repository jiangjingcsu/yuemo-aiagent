package com.yuemo.ai.chat.domain.model.session;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Turn 可控终结原因枚举。
 * <p>
 * 表示一个 turn 以 {@code TurnEnded}（正常终结）方式结束时的具体原因。 与 {@link TurnFailed}（异常终结）严格区分：异常终结一律走
 * {@code TurnFailed}， 不混用 {@code TurnEnded(ERROR)}，保证"可控终结 vs 异常终结"边界清晰。
 * </p>
 * <p>
 * 对齐设计文档 8.4 / 9.5 节，去除 {@code ERROR} 与 {@code COMPACTION_BOUNDARY}： 前者语义归属
 * {@link TurnFailed}；后者不构成 turn 终结原因（压缩仅修改 LLM 视图，不结束 turn）。
 * </p>
 */
public enum TurnEndReason {

	/** 正常完成：LLM 自然停止输出，无工具调用继续 */
	NORMAL("normal", "正常完成"),
	/** 达到 step 数上限：LLM 以 tool_choice=none 输出最终文本后可控终结 */
	STEP_LIMIT_REACHED("step_limit_reached", "达到 step 数上限"),
	/** 输出被截断：finish=length/pause_turn 且含 tool call 时全部截断不执行，可控终结 */
	OUTPUT_TRUNCATED("output_truncated", "输出被截断"),
	/** 用户取消：用户点击停止按钮或主动中断 */
	USER_CANCELLED("user_cancelled", "用户取消");

	private final String code;

	private final String desc;

	TurnEndReason(String code, String desc) {
		this.code = code;
		this.desc = desc;
	}

	@JsonValue
	public String code() {
		return code;
	}

	public String desc() {
		return desc;
	}

	public static TurnEndReason fromCode(String code) {
		if (code == null) {
			return null;
		}
		for (TurnEndReason reason : values()) {
			if (reason.code.equals(code)) {
				return reason;
			}
		}
		throw new IllegalArgumentException("未知的 turn 终结原因: " + code);
	}

}
