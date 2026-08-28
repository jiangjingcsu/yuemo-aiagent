package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.domain.enums.InputMode;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.message.MessagePart;

/**
 * prompt admit 请求 DTO。
 * <p>
 * 支持两种输入形式：
 * <ul>
 * <li>纯文本：仅传 {@code prompt}，向后兼容老客户端</li>
 * <li>结构化 parts：传 {@code parts} 数组（text/skill/command 多态），前端 contenteditable
 * 输入框序列化产出。parts 非空时后端优先按 parts 解析，忽略 {@code prompt}</li>
 * </ul>
 * 两者至少有一个非空，由 SessionApplicationService.admitPrompt 入口校验。
 * </p>
 * <p>
 * agent / provider / model 不在 prompt 请求中携带：agent 创建时固化在 session 属性，模型走 session 的
 * {@code switchModel}，运行时不再按 per-turn prompt 覆盖。
 * </p>
 * <p>
 * {@code attachments} 携带用户上传的图片附件列表（{@link MediaRef}）， 直接复用 domain 层 record，避免重复定义
 * DTO。旧客户端请求未携带此字段时，Jackson 反序列化传 null， compact 构造器兜底为空 List 保证下游非 null。
 * </p>
 * <p>
 * {@code inputMode} 标记用户输入来源（"text" 打字 / "voice" 语音转写），语音输入时 MessageStore 构建 LLM
 * 视图会注入语音上下文包装。接收 String 而非枚举：未知值/缺失容错降级为 text（来源标记是增强信息， 坏值不阻断消息发送）。
 * </p>
 *
 * @param prompt 用户提问文本（与 parts 至少有一个非空）
 * @param parts 结构化输入部分数组（text/skill/command），可为 null 或空
 * @param attachments 用户上传的图片附件列表（{@link MediaRef}），可为 null 或空
 * @param inputMode 用户输入来源（"text"/"voice"），可为 null（默认 text）
 */
public record AdmitPromptRequest(String prompt, List<MessagePart> parts, List<MediaRef> attachments, String inputMode) {

	public AdmitPromptRequest {
		// 兜底 null 为空 List：Jackson 反序列化旧请求时 attachments 字段缺失会传 null
		if (attachments == null) {
			attachments = List.of();
		}
	}

	/** 转换为应用层命令（透传 attachments，inputMode 容错解析为枚举） */
	public AdmitPromptCommand toCommand() {
		return new AdmitPromptCommand(prompt, parts, List.of(), Map.of(), attachments, InputMode.fromValue(inputMode));
	}

}
