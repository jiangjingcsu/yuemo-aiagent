package com.yuemo.ai.chat.application.command;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.InputMode;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.message.MessagePart;

/**
 * prompt admit 命令。
 * <p>
 * POST /api/session/:id/prompt 的请求参数。admitPrompt 同步返回 messageId， 异步触发 chatStream 推送事件到
 * SSE 事件流。
 * </p>
 * <p>
 * 支持两种输入形式：纯文本（{@link #prompt}）或结构化 parts（{@link #parts}）。 parts 非空时由
 * SessionApplicationService.admitPrompt 入口解析为最终 prompt 文本（skill part 转为
 * {@code <skill name="xxx" />} 标记）， 解析后构造新
 * command（prompt=含标记文本，parts=null，referencedSkills + skillDescriptions）传给后续逻辑。
 * </p>
 * <p>
 * agent / provider / model 不在 prompt 命令中携带：agent 创建时固化在 session 属性，模型走 session 的
 * {@code switchModel}（改 session meta），运行时不再按 per-turn prompt 覆盖。
 * </p>
 * <p>
 * {@link #attachments} 携带用户上传的图片附件列表（{@link MediaRef}）， 由 ChatStreamOrchestrator 透传到
 * {@code Session.appendUserMessage(messageId, prompt, ..., attachments)}， 最终经 Prompted
 * 事件进入 ChatContextMessage.media。null 时由 compact 构造器兜底为空 List。
 * </p>
 *
 * @param prompt 用户提问文本（与 parts 至少有一个非空）
 * @param parts 结构化输入部分数组（text/skill/command），可为 null 或空
 * @param referencedSkills 用户通过 / 引用的 skill 名称列表，由 resolveParts 从 parts 中提取
 * @param skillDescriptions skill name -> description 映射，供 MessageStore 替换标记为 description
 * @param attachments 用户上传的图片附件列表（{@link MediaRef}），空 List 表示无附件
 * @param inputMode 用户输入来源（打字/语音转写），null 时兜底 {@link InputMode#TEXT}； 由
 * ChatStreamOrchestrator 透传到 Prompted 事件持久化，MessageStore 构建 LLM 视图时据此注入语音上下文
 */
public record AdmitPromptCommand(String prompt, List<MessagePart> parts, List<String> referencedSkills,
		Map<String, String> skillDescriptions, List<MediaRef> attachments, InputMode inputMode) {

	public AdmitPromptCommand {
		// 兜底 null 为空 List，避免下游消费端再判空
		if (attachments == null) {
			attachments = List.of();
		}
		// 旧调用方/旧客户端未携带来源标记时兜底为打字输入
		if (inputMode == null) {
			inputMode = InputMode.TEXT;
		}
	}

	/**
	 * 兼容无 referencedSkills、无 attachments 的构造工厂（纯文本模式，默认打字输入）。
	 */
	public AdmitPromptCommand(String prompt, List<MessagePart> parts) {
		this(prompt, parts, List.of(), Map.of(), List.of(), InputMode.TEXT);
	}
}
