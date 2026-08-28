package com.yuemo.ai.chat.domain.model.session.usage;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * LLM 完成原因枚举。
 * <p>
 * 表示 assistant turn 结束的原因，统一映射各 provider 的 finish_reason/stop_reason 字符串。 覆盖 OpenAI 与
 * Anthropic 的全部标准值，未知值默认为 STOP（与 spring-ai 的 String 透传策略对齐—— spring-ai 故意不枚举， 因为各
 * provider 值差异大）。
 * </p>
 * <p>
 * 触发"继续"按钮的值：{@link #LENGTH}（max_tokens 截断）、{@link #PAUSE_TURN}（Anthropic 暂停）。
 * </p>
 */
public enum FinishReason {

	STOP("stop", "LLM正常完成输出，已自然停止"), LENGTH("length", "LLM的输出超过MaxToken限制，LLM强制停止。请增大model的MaxToken参数"),
	TOOL_CALLS("tool_calls", "LLM决定调用工具，等待工具执行结果后继续"), CONTENT_FILTER("content_filter", "LLM输出被内容安全策略过滤，请调整输入内容"),
	/** Anthropic 命中自定义停止序列（正常停止，无需继续按钮） */
	STOP_SEQUENCE("stop_sequence", "LLM命中自定义停止序列，正常停止"),
	/** Anthropic 拒绝回答（安全策略，用户需改输入，无需继续按钮） */
	REFUSAL("refusal", "LLM拒绝回答，可能触发安全策略，请调整问题"),
	/** Anthropic 暂停（如 token 预算耗尽，可续生成，需继续按钮） */
	PAUSE_TURN("pause_turn", "LLM因token预算耗尽暂停，可点击继续按钮续生成"), ERROR("error", "LLM响应过程中发生错误");

	private final String code;

	private final String desc;

	FinishReason(String code, String desc) {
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

	public static FinishReason fromCode(String code) {
		if (code == null) {
			return null;
		}
		for (FinishReason r : values()) {
			if (r.code.equals(code)) {
				return r;
			}
		}
		throw new IllegalArgumentException("未知的完成原因: " + code);
	}

	/**
	 * 从 LLM provider 的原始 finish_reason 字符串解析为枚举。
	 * <p>
	 * 各家 provider 的 finish_reason 字符串不一致（如 Anthropic 用 "end_turn"，OpenAI 用 "stop"），
	 * 本方法统一映射到 domain 枚举。null 或未知值默认为 STOP。
	 * </p>
	 * <p>
	 * 覆盖值：OpenAI（stop/length/tool_calls/content_filter）、
	 * Anthropic（end_turn/max_tokens/tool_use/ stop_sequence/pause_turn/refusal）、
	 * 腾讯混元兼容（sensitive→CONTENT_FILTER）。
	 * </p>
	 * @param apiReason provider 返回的原始 finish_reason
	 * @return 对应的枚举值
	 */
	public static FinishReason fromApiReason(String apiReason) {
		if (apiReason == null) {
			return STOP;
		}
		return switch (apiReason.toLowerCase()) {
			case "stop", "end_turn" -> STOP;
			case "length", "max_tokens" -> LENGTH;
			case "tool_calls", "tool_use" -> TOOL_CALLS;
			case "content_filter", "sensitive" -> CONTENT_FILTER;
			case "stop_sequence" -> STOP_SEQUENCE;
			case "pause_turn" -> PAUSE_TURN;
			case "refusal" -> REFUSAL;
			default -> STOP;
		};
	}

}
