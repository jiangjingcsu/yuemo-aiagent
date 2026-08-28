package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;

import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;

/**
 * {@link ChatContextMessageConverter} 多模态转换单元测试。
 * <p>
 * 聚焦领域层 {@link ChatContextMessage} 到 Spring AI {@link Message} 的正向转换，覆盖
 * spec「多模态图片识别集成」Task 13.2 要求的场景：
 * </p>
 * <ul>
 * <li>带 media 的 USER 消息转换：{@link MediaRef} → Spring AI {@link Media}</li>
 * <li>base64 形态媒体：按 {@code mediaId} + {@code sessionId} 经 {@link MediaStoragePort}
 * 读回字节重编码 data URL</li>
 * <li>文件缺失等异常：记 warn 返回占位图，不阻断 LLM 上下文</li>
 * <li>不带 media 的 USER 消息转换：退化为纯文本 UserMessage（与改造前行为一致）</li>
 * <li>带多个 media 的 USER 消息：保序不丢图</li>
 * <li>COMPACTION 消息：以 user 角色映射为 UserMessage，作为上下文信息发给 LLM</li>
 * </ul>
 * <p>
 * 测试不启动 Spring 容器，直接构造 {@code new ChatContextMessageConverter(mockMediaStoragePort)} 调用
 * {@link ChatContextMessageConverter#toSpringAiMessages(List, SessionId)}，与同包
 * {@code ChatResponseProcessorReasoningTest} 同模式。
 * </p>
 */
class ChatContextMessageConverterTest {

	/** 测试用 messageId（模拟 PromptMessageId.value() 字符串值，"msg_" 前缀） */
	private static final String MESSAGE_ID = "msg_001";

	/** 测试用图片 URL（带 .png 后缀，用于校验 mimeType 推断） */
	private static final String IMAGE_URL = "https://imgchr.com/i/abc.png";

	/** 测试用图片 URL（带 .jpg 后缀，用于校验 mimeType 推断） */
	private static final String JPEG_URL = "https://imgchr.com/i/photo.jpg";

	/** 测试用会话 ID（base64 媒体按 mediaId 定位会话媒体目录） */
	private static final SessionId SESSION_ID = SessionId.of("ses_test");

	/** mock 媒体存储端口（url 分支不触达，base64 分支 mock loadBytes 返回字节） */
	private MediaStoragePort mediaStoragePort;

	/** 被测转换器（Spring bean 用法：构造注入 MediaStoragePort） */
	private ChatContextMessageConverter converter;

	@BeforeEach
	void setUp() {
		mediaStoragePort = mock(MediaStoragePort.class);
		converter = new ChatContextMessageConverter(mediaStoragePort);
	}

	/**
	 * 带 media 的 USER 消息转换：单个 MediaRef → UserMessage.getMedia() 非空且 data 为 URL 字符串。
	 * <p>
	 * 验证：
	 * <ul>
	 * <li>返回的消息类型为 {@link UserMessage}</li>
	 * <li>{@link UserMessage#getMedia()} 非空、size=1</li>
	 * <li>该 Media 的 data（{@link Media#getData()}）为 URL 字符串（Spring AI
	 * {@link Media.Builder#data(URI)} 内部已把 URI 转为 toString() 字符串）</li>
	 * <li>mimeType 从 URL 后缀推断为 image/png</li>
	 * </ul>
	 * </p>
	 */
	@Test
	void should_convert_user_message_with_media_to_spring_ai_user_message_with_media() {
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "请识别这张图片", List.of(MediaRef.imageRef(IMAGE_URL)));

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		assertThat(result).hasSize(1);
		assertThat(result.get(0)).isInstanceOf(UserMessage.class);
		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getText()).isEqualTo("请识别这张图片");
		assertThat(userMessage.getMedia()).isNotNull().hasSize(1);
		// Media.data 在 Spring AI 2.0 中 URI 形式存储为 uri.toString()（字符串）
		Media media = userMessage.getMedia().get(0);
		assertThat(media.getData()).isEqualTo(IMAGE_URL);
		assertThat(media.getMimeType()).isEqualTo(Media.Format.IMAGE_PNG);
	}

	/**
	 * 带多个 media 的 USER 消息转换：保留全部图片 URL，顺序与输入一致。
	 * <p>
	 * 验证多图场景（用户一次发送多张图片）下转换器不丢图、不重排顺序。
	 * </p>
	 */
	@Test
	void should_preserve_all_media_in_order_when_user_message_has_multiple_media() {
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "对比这两张图",
				List.of(MediaRef.imageRef(IMAGE_URL), MediaRef.imageRef(JPEG_URL)));

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getMedia()).hasSize(2);
		assertThat(userMessage.getMedia().get(0).getData()).isEqualTo(IMAGE_URL);
		assertThat(userMessage.getMedia().get(0).getMimeType()).isEqualTo(Media.Format.IMAGE_PNG);
		assertThat(userMessage.getMedia().get(1).getData()).isEqualTo(JPEG_URL);
		assertThat(userMessage.getMedia().get(1).getMimeType()).isEqualTo(Media.Format.IMAGE_JPEG);
	}

	/**
	 * base64 形态媒体转换：按 mediaId + sessionId 经 {@link MediaStoragePort#loadBytes} 读回字节，重编码为
	 * data URL。
	 * <p>
	 * 验证 {@link MediaRef#isBase64()} 分支新逻辑（Task 3 核心）：mock loadBytes 返回字节后，Spring
	 * {@link Media} 的 data 应为 {@code data:<mimeType>;base64,<Base64 编码>}，mimeType 取 ref 的
	 * {@code mimeType}；并校验 mediaId/sessionId 确实透传给了媒体存储。
	 * </p>
	 */
	@Test
	void should_rebuild_base64_media_from_storage_when_ref_is_base64() {
		byte[] imageBytes = "fake-png-bytes".getBytes(StandardCharsets.UTF_8);
		String expectedDataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(imageBytes);
		MediaRef ref = MediaRef.imageBase64("media_1", "image/png");
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "识别这张图片", List.of(ref));
		when(mediaStoragePort.loadBytes(ref, SESSION_ID)).thenReturn(imageBytes);

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getMedia()).hasSize(1);
		Media media = userMessage.getMedia().get(0);
		assertThat(media.getData()).isEqualTo(expectedDataUrl);
		assertThat(media.getMimeType()).isEqualTo(Media.Format.IMAGE_PNG);
		// mediaId + sessionId 确实经 loadBytes 定位会话媒体目录
		verify(mediaStoragePort).loadBytes(ref, SESSION_ID);
	}

	/**
	 * base64 形态媒体文件缺失：记 warn 返回占位图，不阻断 LLM 上下文。
	 * <p>
	 * 验证 {@link MediaStoragePort#loadBytes} 抛
	 * {@link IllegalStateException}（文件缺失，信任边界快速失败）时， 转换不抛异常、仍产出带 media 的 UserMessage，data
	 * 为合法空白占位 data URL（1x1 透明 GIF）。
	 * </p>
	 */
	@Test
	void should_return_placeholder_when_base64_media_file_missing() {
		MediaRef ref = MediaRef.imageBase64("media_missing", "image/png");
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "识别这张图片", List.of(ref));
		when(mediaStoragePort.loadBytes(ref, SESSION_ID))
			.thenThrow(new IllegalStateException("媒体文件不存在: media_missing"));

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		// 不阻断：仍产出带 media 的 UserMessage（占位图），仅大小 1 张
		assertThat(result).hasSize(1);
		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getMedia()).hasSize(1);
		Media media = userMessage.getMedia().get(0);
		// 占位为合法空白 GIF data URL，避免 LLM 网关收到损坏 image_url
		assertThat(media.getMimeType()).isEqualTo(Media.Format.IMAGE_GIF);
		assertThat((String) media.getData()).startsWith("data:image/gif;base64,");
	}

	/**
	 * 不带 media 的 USER 消息转换：退化为纯文本 UserMessage，与改造前行为一致。
	 * <p>
	 * 验证回归：旧调用方（{@code ChatContextMessage.user(messageId, text)}）走原路径，media 为空 List， 转换后
	 * {@link UserMessage#getMedia()} 为空或 null，不携带任何 image_url 块。这是 spec「用户消息无图片」 场景的回归测试。
	 * </p>
	 */
	@Test
	void should_convert_user_message_without_media_to_plain_text_user_message() {
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "纯文本消息");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		assertThat(result).hasSize(1);
		assertThat(result.get(0)).isInstanceOf(UserMessage.class);
		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getText()).isEqualTo("纯文本消息");
		// 不带 media 时 UserMessage.getMedia() 应为空（Spring AI 默认空 List）
		assertThat(userMessage.getMedia()).isNullOrEmpty();
	}

	/**
	 * 正向转换：COMPACTION 角色映射为 Spring AI UserMessage。
	 * <p>
	 * 验证压缩摘要消息以 user 角色发送给 LLM，作为上下文信息注入。
	 * </p>
	 */
	@Test
	void should_convert_compaction_message_to_user_message_with_marker() {
		ChatContextMessage ctx = ChatContextMessage.compaction(MESSAGE_ID, "此前对话的压缩摘要");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		assertThat(result).hasSize(1);
		assertThat(result.get(0)).isInstanceOf(UserMessage.class);
		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getText()).isEqualTo("此前对话的压缩摘要");
	}

	/**
	 * mimeType 推断兜底：URL 无后缀或非标准后缀时退化为 image/jpeg。
	 * <p>
	 * 验证 {@link ChatContextMessageConverter} 的 mimeType 兜底逻辑：LLM 网关层通常根据实际响应 Content-Type
	 * 重新解析，mimeType 兜底值不影响图片识别结果。
	 * </p>
	 */
	@Test
	void should_fallback_to_jpeg_when_url_has_no_recognizable_extension() {
		String unknownUrl = "https://imgchr.com/i/noextension";
		ChatContextMessage ctx = ChatContextMessage.user(MESSAGE_ID, "无后缀 URL", List.of(MediaRef.imageRef(unknownUrl)));

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		UserMessage userMessage = (UserMessage) result.get(0);
		assertThat(userMessage.getMedia()).hasSize(1);
		Media media = userMessage.getMedia().get(0);
		// 兜底为 image/jpeg
		MimeType mimeType = media.getMimeType();
		assertThat(mimeType).isNotNull();
		assertThat(mimeType.toString()).isEqualTo("image/jpeg");
	}

	/**
	 * 推理内容回传：gate 开启时，assistant 带 toolCalls 且携带推理内容的消息把推理写入 metadata（键 reasoningContent，与
	 * {@code YuemoOpenAiChatModel} 回传 {@code reasoning_content} wire 字段的读取键一致）。
	 */
	@Test
	void should_inject_reasoning_into_assistant_toolcalls_metadata_when_pushReasoning_enabled() {
		ChatContextMessage.ToolCallRef call = new ChatContextMessage.ToolCallRef("call_1", "bash", "{}");
		ChatContextMessage ctx = ChatContextMessage.assistant(MESSAGE_ID, "", List.of(call))
			.withReasoning("reasoningContent", "正在分析...");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID, true);

		AssistantMessage assistantMessage = (AssistantMessage) result.get(0);
		assertThat(assistantMessage.getToolCalls()).hasSize(1);
		assertThat(assistantMessage.getMetadata()).containsEntry("reasoningContent", "正在分析...");
	}

	/**
	 * 推理内容回传：metadata 键跟随接收时的解析 key（dynamic），而非硬编码。当领域消息记录的非默认 {@code reasoningKey}（如
	 * {@code reasoning_content}）时，写入 metadata 的键须与该 key 一致， 保证后续
	 * {@code YuemoOpenAiChatModel} 探测到同一 key 并以对应 wire 字段名回传——「用什么 key 收，就用什么 key 推」。
	 */
	@Test
	void should_use_dynamic_reasoning_key_when_recorded_in_context_message() {
		ChatContextMessage.ToolCallRef call = new ChatContextMessage.ToolCallRef("call_1", "bash", "{}");
		ChatContextMessage ctx = ChatContextMessage.assistant(MESSAGE_ID, "", List.of(call))
			.withReasoning("reasoning_content", "正在思考");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID, true);

		AssistantMessage assistantMessage = (AssistantMessage) result.get(0);
		assertThat(assistantMessage.getMetadata()).containsEntry("reasoning_content", "正在思考");
		assertThat(assistantMessage.getMetadata()).doesNotContainKey("reasoningContent");
	}

	/**
	 * 推理内容回传：gate 关闭（默认 2 参）时，即使消息携带推理内容也不写入 metadata，等价于既有行为。
	 */
	@Test
	void should_not_inject_reasoning_when_pushReasoning_disabled() {
		ChatContextMessage.ToolCallRef call = new ChatContextMessage.ToolCallRef("call_1", "bash", "{}");
		ChatContextMessage ctx = ChatContextMessage.assistant(MESSAGE_ID, "", List.of(call))
			.withReasoning("reasoningContent", "正在分析...");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID);

		AssistantMessage assistantMessage = (AssistantMessage) result.get(0);
		assertThat(assistantMessage.getMetadata()).doesNotContainKey("reasoningContent");
	}

	/**
	 * 推理内容回传：纯文本 assistant 消息（无 toolCalls）即使 gate 开启也不注入推理 metadata（工具调用轮才需回传）。
	 */
	@Test
	void should_not_inject_reasoning_for_plain_text_assistant_even_when_pushReasoning_enabled() {
		ChatContextMessage ctx = ChatContextMessage.assistant(MESSAGE_ID, "纯文本回复")
			.withReasoning("reasoningContent", "不应出现");

		List<Message> result = converter.toSpringAiMessages(List.of(ctx), SESSION_ID, true);

		AssistantMessage assistantMessage = (AssistantMessage) result.get(0);
		assertThat(assistantMessage.getToolCalls()).isNullOrEmpty();
		assertThat(assistantMessage.getMetadata()).doesNotContainKey("reasoningContent");
	}

}
