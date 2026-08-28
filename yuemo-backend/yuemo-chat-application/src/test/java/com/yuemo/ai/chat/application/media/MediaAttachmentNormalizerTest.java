package com.yuemo.ai.chat.application.media;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 媒体附件规范化器（MediaAttachmentNormalizer）单元测试。
 *
 * <p>
 * 覆盖透明转换语义：
 * </p>
 * <ul>
 * <li>base64 附件（url 以 data: 开头）→ 落盘为本地媒体引用，persistBase64 被调用且入参为原 data URL</li>
 * <li>url 附件（http://...）→ 原样透传，persistBase64 不被调用</li>
 * <li>空附件 / null → 安全返回，persistBase64 不被调用</li>
 * <li>混合列表 → 只转换 base64 项</li>
 * </ul>
 *
 * <p>
 * 测试策略：不启动 Spring，mock {@link MediaStoragePort}（同层既有测试风格，JUnit 5 + Mockito + AssertJ）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("媒体附件规范化器（MediaAttachmentNormalizer）")
class MediaAttachmentNormalizerTest {

	/** 测试用会话 ID */
	private static final SessionId SESSION_ID = SessionId.of("ses_test_0000000000000000000");

	@Mock
	private MediaStoragePort mediaStoragePort;

	/** 构造被测组件（mock 存储端口）。 */
	private MediaAttachmentNormalizer normalizer() {
		return new MediaAttachmentNormalizer(mediaStoragePort);
	}

	@Test
	@DisplayName("base64 附件被替换为本地媒体引用，persistBase64 入参为原 data URL")
	void base64_attachment_replaced_with_media_ref() {
		String dataUrl = "data:image/png;base64,abc123";
		MediaRef source = MediaRef.imageRef(dataUrl);
		MediaRef persisted = MediaRef.imageBase64("media_1", "image/png");
		when(mediaStoragePort.persistBase64(dataUrl, SESSION_ID)).thenReturn(persisted);

		List<MediaRef> result = normalizer().normalize(List.of(source), SESSION_ID);

		assertThat(result).containsExactly(persisted);
		verify(mediaStoragePort).persistBase64(dataUrl, SESSION_ID);
	}

	@Test
	@DisplayName("url 附件原样透传，persistBase64 不被调用")
	void url_attachment_passed_through() {
		MediaRef urlRef = MediaRef.imageRef("http://example.com/img.png");

		List<MediaRef> result = normalizer().normalize(List.of(urlRef), SESSION_ID);

		assertThat(result).containsExactly(urlRef);
		assertThat(result.get(0)).isSameAs(urlRef);
		verify(mediaStoragePort, never()).persistBase64(any(), any());
	}

	@Test
	@DisplayName("空附件列表安全返回，persistBase64 不被调用")
	void empty_attachment_safe_return() {
		List<MediaRef> empty = List.of();

		List<MediaRef> result = normalizer().normalize(empty, SESSION_ID);

		assertThat(result).isEmpty();
		verify(mediaStoragePort, never()).persistBase64(any(), any());
	}

	@Test
	@DisplayName("null 附件安全返回，persistBase64 不被调用")
	void null_attachment_safe_return() {
		List<MediaRef> result = normalizer().normalize(null, SESSION_ID);

		assertThat(result).isNull();
		verify(mediaStoragePort, never()).persistBase64(any(), any());
	}

	@Test
	@DisplayName("混合列表只转换 base64 项，url 项原样透传")
	void mixed_list_only_converts_base64() {
		String dataUrl = "data:image/png;base64,xyz";
		MediaRef base64Source = MediaRef.imageRef(dataUrl);
		MediaRef urlRef = MediaRef.imageRef("http://example.com/a.jpg");
		MediaRef persisted = MediaRef.imageBase64("media_2", "image/png");
		when(mediaStoragePort.persistBase64(dataUrl, SESSION_ID)).thenReturn(persisted);

		List<MediaRef> result = normalizer().normalize(List.of(base64Source, urlRef), SESSION_ID);

		assertThat(result).containsExactly(persisted, urlRef);
		verify(mediaStoragePort).persistBase64(dataUrl, SESSION_ID);
	}

}
