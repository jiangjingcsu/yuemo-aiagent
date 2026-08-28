package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.ReasoningKeys;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeType;

/**
 * 领域消息转换器。
 * <p>
 * 将领域层 {@link ChatContextMessage} 转换为 Spring AI
 * {@link Message}：{@link #toSpringAiMessages(List, SessionId)} 将领域消息列表转换为 Spring AI
 * {@link Message} 列表提供给 ChatModel。完整上下文的拼装（system 段合并 + 消息历史 + 动态附件）由
 * {@code ChatContext.contextMessages()} 作为领域规则内聚完成，本转换器只做纯角色转换。
 * </p>
 * <p>
 * base64 形态的媒体引用（{@code MediaRef.isBase64()}）在转换时需要按 {@code mediaId} 从会话媒体目录读取图片字节 重编码为
 * data URL，因此持有 {@link MediaStoragePort} 并按 {@link SessionId} 定位会话媒体目录。
 * </p>
 * <p>
 * 支持的消息角色映射：
 * </p>
 * <ul>
 * <li>{@code user} → {@link UserMessage}</li>
 * <li>{@code assistant} → {@link AssistantMessage}（含 toolCalls 字段）</li>
 * <li>{@code tool} → {@link ToolResponseMessage}（携带工具响应）</li>
 * <li>{@code system} → {@link SystemMessage}</li>
 * <li>{@code compaction} → {@link UserMessage}（压缩摘要以 user 角色发给 LLM，作为上下文信息）</li>
 * </ul>
 */
@Slf4j
@Component
public class ChatContextMessageConverter {

	private final MediaStoragePort mediaStoragePort;

	public ChatContextMessageConverter(MediaStoragePort mediaStoragePort) {
		this.mediaStoragePort = mediaStoragePort;
	}

	/**
	 * 便捷重载：默认不推送推理内容（pushReasoning=false，等价于原有行为）。
	 * @param context 领域消息列表
	 * @param sessionId 当前会话 ID
	 * @return Spring AI 消息列表
	 */
	public List<Message> toSpringAiMessages(List<ChatContextMessage> context, SessionId sessionId) {
		return toSpringAiMessages(context, sessionId, false);
	}

	/**
	 * 将领域消息列表转换为 Spring AI 消息列表。
	 * @param context 领域消息列表
	 * @param sessionId 当前会话 ID（base64 媒体按 mediaId 定位会话媒体目录读取）
	 * @param pushReasoning 是否启用"推理内容回传"（gate 由调用方按当前模型的 {@code pushReasoningToLlm} 配置判定，
	 * 默认关闭）。仅对 assistant 带 toolCalls 且携带推理内容的消息生效
	 * @return Spring AI 消息列表
	 */
	public List<Message> toSpringAiMessages(List<ChatContextMessage> context, SessionId sessionId,
			boolean pushReasoning) {
		List<Message> messages = new ArrayList<>(context.size());
		for (ChatContextMessage ctx : context) {
			messages.add(toSpringAiMessage(ctx, sessionId, pushReasoning));
		}
		return messages;
	}

	/**
	 * 将单条领域消息转换为 Spring AI 消息。
	 * @param ctx 领域消息
	 * @param sessionId 当前会话 ID（透传给 base64 媒体读取）
	 * @param pushReasoning 推理内容回传 gate（透传给 assistant 消息转换）
	 * @return Spring AI 消息
	 */
	private Message toSpringAiMessage(ChatContextMessage ctx, SessionId sessionId, boolean pushReasoning) {
		String text = ctx.text();
		return switch (ctx.role()) {
			case USER -> toUserMessage(ctx, text, sessionId);
			case ASSISTANT -> toAssistantMessage(ctx, text, pushReasoning);
			case TOOL -> toToolResponseMessage(ctx);
			case SYSTEM -> SystemMessage.builder().text(text).build();
			case COMPACTION -> UserMessage.builder().text(text).build();
		};
	}

	/**
	 * 转换 user 消息。
	 * <p>
	 * 多模态支持：当 {@code ctx.media()} 非空时，把每个 {@link MediaRef} 转为 Spring AI {@link Media}（URL
	 * 或 base64 形式）， 构造带 media 的 {@link UserMessage}，让 LLM 收到 {@code image_url} 块；media
	 * 为空时退化为纯文本 UserMessage， 与改造前完全一致。
	 * </p>
	 * <p>
	 * ponytail: Spring AI 2.0 {@code Media} 位于 {@code org.springframework.ai.content} 包，
	 * 没有 {@code Media.ofUrl(url)} 静态工厂（spec 描述与实际不符），必须用 {@link Media#builder()} +
	 * {@link Media.Builder#mimeType(MimeType)} + {@link Media.Builder#data(Object)}
	 * 构造。mimeType 必填，从 URL 后缀推断， 推断不出用 {@code image/jpeg} 兜底—— LLM 网关层（如 OpenAI
	 * 兼容）通常会重新解析 URL，mimeType 仅用于协议层标记， 兜底值不影响实际图片识别。
	 * </p>
	 */
	private Message toUserMessage(ChatContextMessage ctx, String text, SessionId sessionId) {
		List<MediaRef> mediaRefs = ctx.media();
		if (mediaRefs == null || mediaRefs.isEmpty()) {
			return UserMessage.builder().text(text).build();
		}
		List<Media> springMedia = mediaRefs.stream()
			.map(ref -> toSpringMedia(ref, sessionId))
			.collect(Collectors.toList());
		return UserMessage.builder().text(text).media(springMedia).build();
	}

	/**
	 * 媒体文件缺失/读取失败时的占位 data URL（1x1 透明 GIF）。
	 * <p>
	 * ponytail: base64 媒体读取失败时返回一个「合法但空白」的占位图而不是抛异常或空串——抛异常会阻断整个 LLM 上下文重建，空串 data URL 会让
	 * OpenAI 网关发出损坏的 {@code image_url.url=""}。1x1 透明 GIF 是普遍支持的 最小合法图片，模型侧视为无内容。天花板：占位为固定
	 * GIF 与原始 mimeType 可能不一致，仅用于失败兜底，不影响正常路径。
	 * </p>
	 */
	private static final String MISSING_MEDIA_PLACEHOLDER = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7";

	/**
	 * {@link MediaRef} → Spring AI {@link Media}。
	 * <p>
	 * 两种形式：
	 * <ul>
	 * <li>base64 形式：按 {@code ref.mediaId()} + {@code sessionId} 经
	 * {@link MediaStoragePort#loadBytes} 从 会话媒体目录读回图片字节，重编码为 data
	 * URL（{@code data:<mimeType>;base64,<payload>}），mimeType 取
	 * {@code ref.mimeType()}（推断不出用 {@code image/jpeg} 兜底）。文件缺失/读取失败等异常记 warn 并返回
	 * {@link #MISSING_MEDIA_PLACEHOLDER} 占位，不阻断 LLM 上下文</li>
	 * <li>URL 形式：data 为 URI，mimeType 从 URL 后缀推断，推断不出用 {@code image/jpeg} 兜底（逻辑不变）</li>
	 * </ul>
	 * </p>
	 * <p>
	 * ponytail: Spring AI OpenAI 兼容网关把 String 形式的 media data 当作 URL 或用户已加前缀的 base64 data
	 * URL 处理（参见 {@code OpenAiChatModel}），故 base64 形式直接把 data URL 字符串塞进 data 即可。
	 * </p>
	 */
	private Media toSpringMedia(MediaRef ref, SessionId sessionId) {
		if (ref.isBase64()) {
			try {
				byte[] bytes = mediaStoragePort.loadBytes(ref, sessionId);
				String dataUrl = "data:" + ref.mimeType() + ";base64," + Base64.getEncoder().encodeToString(bytes);
				return Media.builder().mimeType(resolveMimeTypeFromBase64(dataUrl)).data(dataUrl).build();
			}
			catch (RuntimeException e) {
				// 文件缺失/读取失败等异常：记 warn 返回占位，不阻断 LLM 上下文（图片缺失不致命）
				log.warn("[MEDIA] 按 mediaId={} 读取媒体失败，返回占位图: {}", ref.mediaId(), e.getMessage());
				return Media.builder().mimeType(Media.Format.IMAGE_GIF).data(MISSING_MEDIA_PLACEHOLDER).build();
			}
		}
		return Media.builder().mimeType(resolveMimeTypeFromUrl(ref.url())).data(URI.create(ref.url())).build();
	}

	/**
	 * 从 base64 data URL 前缀推断图片 mimeType（ponytail: 简单前缀匹配，够用即可）。
	 * <p>
	 * 期望 base64Data 形如 {@code data:image/png;base64,...}，从前缀提取 mimeType。无前缀或前缀非标准时退化为
	 * {@code image/jpeg}——LLM 网关层通常根据实际响应 Content-Type 重新解析，mimeType 兜底值不影响图片识别结果。
	 * </p>
	 * <p>
	 * 天花板：仅识别 data URL 前缀中的固定 4 种图片 mimeType，未来如需支持 audio/video 等多模态，需扩展此方法。
	 * </p>
	 */
	private static MimeType resolveMimeTypeFromBase64(String base64Data) {
		String lower = base64Data.toLowerCase();
		if (lower.startsWith("data:")) {
			int semiIdx = lower.indexOf(';');
			if (semiIdx > 5) {
				String mimeType = lower.substring(5, semiIdx);
				return switch (mimeType) {
					case "image/png" -> Media.Format.IMAGE_PNG;
					case "image/gif" -> Media.Format.IMAGE_GIF;
					case "image/webp" -> Media.Format.IMAGE_WEBP;
					case "image/jpeg", "image/jpg" -> Media.Format.IMAGE_JPEG;
					default -> Media.Format.IMAGE_JPEG;
				};
			}
		}
		return Media.Format.IMAGE_JPEG;
	}

	/**
	 * 从 URL 后缀推断图片 mimeType（ponytail: 简单后缀匹配，够用即可）。
	 * <p>
	 * 天花板：URL 无后缀或后缀非标准时退化为 {@code image/jpeg}—— LLM 网关层通常根据实际响应 Content-Type
	 * 重新解析，mimeType 兜底值不影响图片识别结果。如需精确推断，可后续升级为 HTTP HEAD 探测 + 缓存策略。
	 * </p>
	 */
	private static MimeType resolveMimeTypeFromUrl(String url) {
		String lower = url.toLowerCase();
		int queryIdx = lower.indexOf('?');
		if (queryIdx > 0) {
			lower = lower.substring(0, queryIdx);
		}
		if (lower.endsWith(".png")) {
			return Media.Format.IMAGE_PNG;
		}
		if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
			return Media.Format.IMAGE_JPEG;
		}
		if (lower.endsWith(".gif")) {
			return Media.Format.IMAGE_GIF;
		}
		if (lower.endsWith(".webp")) {
			return Media.Format.IMAGE_WEBP;
		}
		return Media.Format.IMAGE_JPEG;
	}

	/**
	 * 转换 assistant 消息。
	 * <p>
	 * assistant 消息可能携带 toolCalls（LLM 决定调用工具时的响应）。
	 * </p>
	 * <p>
	 * 推理内容回传：当 gate {@code pushReasoning} 为 true 且本消息携带非空 {@code reasoning()} 时，把推理内容 写入
	 * assistant 消息的 {@code metadata}。metadata 键取 {@code ctx.reasoningKey()}（即接收时
	 * {@code ReasoningEnded} 携带的解析 key，老数据为 null 时由 {@code ReasoningKeys} 兜底默认 key），下游
	 * {@code YuemoOpenAiChatModel} 探测该 key 并映射为对应 wire 字段名回传——保证「用什么 key 收， 就用什么 key
	 * 推」。仅带 toolCalls 的 assistant 消息放行回传：推理按 step 关联到 assistant 消息（纯文本也会误入存储， 见
	 * MessageStore），但按 DeepSeek 官方语义「无工具调用轮次的 reasoning_content 回传会被 API 忽略、无需回传」，
	 * 故纯文本回复轮不放行（早退分支丢弃 reasoning）。
	 * </p>
	 */
	private static Message toAssistantMessage(ChatContextMessage ctx, String text, boolean pushReasoning) {
		List<ChatContextMessage.ToolCallRef> toolCalls = ctx.toolCalls();
		if (toolCalls == null || toolCalls.isEmpty()) {
			return AssistantMessage.builder().content(text).build();
		}

		List<AssistantMessage.ToolCall> springToolCalls = toolCalls.stream()
			.map(tc -> new AssistantMessage.ToolCall(tc.id(), tc.type(), tc.name(), tc.arguments()))
			.collect(Collectors.toList());

		// Spring AI AssistantMessage 构造器为 protected，必须用 Builder
		AssistantMessage.Builder builder = AssistantMessage.builder().content(text).toolCalls(springToolCalls);
		if (pushReasoning) {
			String reasoning = ctx.reasoning();
			if (reasoning != null && !reasoning.isBlank()) {
				// metadata 键复用接收时的解析 key（null 兜底默认 key），Spring AI 2.x 的
				// AssistantMessage.Builder 用 properties(Map) 承载扩展元数据。
				String metadataKey = ReasoningKeys.resolveMetadataKey(ctx.reasoningKey());
				builder.properties(Map.of(metadataKey, reasoning));
			}
		}
		return builder.build();
	}

	/**
	 * microcompact 清除后发给 LLM 的占位符文本（对齐 CC/opencode 的 `[Old tool result content cleared]`）
	 */
	private static final String CLEARED_TOOL_RESULT_PLACEHOLDER = "[已清理的旧工具结果]";

	/**
	 * 转换 tool 消息。
	 * <p>
	 * tool 消息携带工具响应列表。当 {@code clearedAt} 非 null（被 microcompact 标记清除）时， 所有 responseData
	 * 替换为占位符 {@link #CLEARED_TOOL_RESULT_PLACEHOLDER}，原始数据保留在 jsonl 中不变。 对齐 Claude Code
	 * Time-based MC 和 opencode compacted 标记的语义。
	 * </p>
	 */
	private static Message toToolResponseMessage(ChatContextMessage ctx) {
		List<ChatContextMessage.ToolResponseRef> responses = ctx.toolResponses();
		if (responses == null || responses.isEmpty()) {
			// ponytail: 空 tool 消息退化为空 ToolResponseMessage，避免 NPE
			return ToolResponseMessage.builder().build();
		}

		List<ToolResponseMessage.ToolResponse> springResponses = responses.stream().map(r -> {
			// clearedAt 非 null 表示被 microcompact 清除，responseData 替换为占位符
			String data = (ctx.clearedAt() != null) ? CLEARED_TOOL_RESULT_PLACEHOLDER : r.responseData();
			return new ToolResponseMessage.ToolResponse(r.id(), r.name(), data);
		}).collect(Collectors.toList());

		return ToolResponseMessage.builder().responses(springResponses).build();
	}

}