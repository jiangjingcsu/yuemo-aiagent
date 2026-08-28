package com.yuemo.ai.chat.domain.model.session.event;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.domain.enums.InputMode;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

/**
 * 事件：用户提交 prompt。
 * <p>
 * type: session.next.prompted, durable: true
 * </p>
 * <p>
 * 对齐 opencode 真两段式：promote（append）阶段产出本事件，将用户消息正式写入对话历史。 由异步段 doStart 开头调用，与
 * {@link PromptAdmitted}（同步段）分离。
 * </p>
 * <p>
 * prompt 中 skill/command/file/directory 引用以统一
 * {@code <yuemo_ref kind="skill|command|file|directory" ... />} 标记包裹，前端解析标记渲染为 chip 组件。
 * skillDescriptions 携带 name -> description 映射，供 MessageStore 在构建 LLM message 时将标记替换为
 * description + 提醒调用。
 * </p>
 * <p>
 * media 携带用户消息的图片附件列表（{@link MediaRef}），供 MessageStore 在回放时把 media 透传到
 * {@code ChatContextMessage.user(messageId, text, media)}。 旧事件（无 media 字段）反序列化时由 compact
 * 构造器兜底为空 List，保证向后兼容。
 * </p>
 * <p>
 * inputMode 标记用户输入来源（打字/语音转写）。prompt 字段<b>永远存转写原文</b>（前端显示 + 历史回放用）； voice 来源的消息由
 * MessageStore 构建 LLM 视图时动态包装语音上下文（存储与 LLM 视图分离）。 旧事件（无 inputMode 字段）反序列化时由 compact 构造器兜底
 * {@link InputMode#TEXT}。
 * </p>
 *
 * @param turnId 归属的 turn ID（由 Session.appendUserMessage 从 currentTurnId 填充）
 * @param promptMessageId 用户消息 ID（"msg_" 前缀）
 * @param prompt 用户输入文本（含统一 {@code <yuemo_ref kind="skill|file|directory" .../>}
 * 标记，前端显示用此字段）
 * @param referencedSkills 用户通过 / 引用的 skill 名称列表（空列表表示无引用）
 * @param skillDescriptions skill name -> description 映射（空 Map 表示无引用，供 MessageStore 替换标记）
 * @param media 用户消息图片附件列表（{@link MediaRef}），空 List 表示无附件； null 时由 compact 构造器兜底为空 List
 * @param inputMode 用户输入来源（null 时由 compact 构造器兜底 {@link InputMode#TEXT}）
 */
@SessionEventType(SessionEventTypes.PROMPTED)
public record Prompted(SessionId sessionId, TurnId turnId, PromptMessageId promptMessageId, String prompt,
		List<String> referencedSkills, Map<String, String> skillDescriptions, List<MediaRef> media, InputMode inputMode,
		Instant timestamp) implements SessionEvent {

	public Prompted {
		EventValidations.requireNonNull(sessionId, "sessionId");
		EventValidations.requireNonNull(turnId, "turnId");
		EventValidations.requireNonNull(promptMessageId, "promptMessageId");
		EventValidations.requireNonBlank(prompt, "prompt");
		// 旧事件反序列化时集合字段可能缺失（null），兜底为空集合并做不可变拷贝
		referencedSkills = EventValidations.nullableListToEmpty(referencedSkills);
		skillDescriptions = EventValidations.nullableMapToEmpty(skillDescriptions);
		media = EventValidations.nullableListToEmpty(media);
		// 旧事件 JSON 无 inputMode 字段时 Jackson 传 null，兜底为 TEXT（旧数据全部视为打字输入）
		if (inputMode == null) {
			inputMode = InputMode.TEXT;
		}
		EventValidations.requireNonNull(timestamp, "timestamp");
	}

	/**
	 * 兼容无 skill 引用、无图片附件的构造工厂（默认打字输入）。
	 */
	public static Prompted of(SessionId sessionId, TurnId turnId, PromptMessageId promptMessageId, String prompt,
			Instant timestamp) {
		return new Prompted(sessionId, turnId, promptMessageId, prompt, List.of(), Map.of(), List.of(), InputMode.TEXT,
				timestamp);
	}
}
