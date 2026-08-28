package com.yuemo.ai.chat.domain.enums;

/**
 * 用户输入来源模式。
 * <p>
 * 标记用户消息是手动打字（{@link #TEXT}）还是语音输入转写（{@link #VOICE}）。随 {@code AdmitPromptRequest} ->
 * {@code AdmitPromptCommand} -> {@code Prompted} 事件透传持久化， MessageStore 构建 LLM
 * 视图时据此决定是否注入语音上下文包装（参考 Claude Code / TRAE 的 system-reminder 消息级注入机制）。
 * </p>
 * <p>
 * <b>存储与 LLM 视图分离</b>：{@code Prompted.prompt} 永远存转写原文（前端显示 + 历史回放用）， voice 来源的消息仅在
 * MessageStore 转成 {@code ChatContextMessage} 时动态包装为 {@code <user_input>} +
 * {@code <system-reminder>} 结构发给 LLM。历史事件 JSON 无此字段时由 compact 构造器兜底
 * {@link #TEXT}（旧数据全部视为打字输入，零迁移）。
 * </p>
 */
public enum InputMode {

	/** 手动打字输入（默认，兼容旧客户端与旧事件） */
	TEXT,

	/** 语音输入转写（ASR 产物，LLM 收到语音上下文包装） */
	VOICE;

	/**
	 * 容错解析：null/未知值一律返回 {@link #TEXT}。
	 * <p>
	 * DTO 层接收前端任意字符串（如 "voice"/"VOICE"/拼写错误），解析失败降级为 TEXT 而非抛错 —— 来源标记是增强信息，坏值不应阻断消息发送。
	 * </p>
	 */
	public static InputMode fromValue(String value) {
		if (value == null || value.isBlank()) {
			return TEXT;
		}
		try {
			return InputMode.valueOf(value.trim().toUpperCase());
		}
		catch (IllegalArgumentException e) {
			return TEXT;
		}
	}

}
