package com.yuemo.ai.chat.interfaces.controller;

import java.util.Optional;

import com.yuemo.ai.chat.domain.model.chatcontext.MediaRef;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.media.MediaStoragePort;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MediaController API 契约测试。
 * <p>
 * 验证 {@code GET /api/sessions/{sid}/media/{mediaId}} 的读取链路：
 * </p>
 * <ul>
 * <li>正向：200 + image/jpeg + 图片字节（mock {@link MediaStoragePort} 返回字节）</li>
 * <li>反向：会话不存在 → 404 SESSION_NOT_FOUND；非法 mediaId（非 media_ 前缀）→ 400 BAD_REQUEST</li>
 * </ul>
 * <p>
 * 文件缺失由 {@link MediaStoragePort#loadBytes} 抛 IllegalStateException， 属
 * GlobalExceptionHandler 兜底 500 路径，此处不重复断言。
 * </p>
 */
@WebFluxTest(controllers = MediaController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { MediaController.class, GlobalExceptionHandler.class })
class MediaControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	MediaStoragePort mediaStoragePort;

	@MockitoBean
	SessionRepository sessionRepository;

	/** GET /api/sessions/{sid}/media/{mediaId} 会话存在 + 文件存在应返回 200 + image/jpeg + 图片字节 */
	@Test
	void should_return_200_with_image_bytes_when_session_and_file_exist() {
		byte[] image = new byte[] { 0x1, 0x2, 0x3, 0x4 };
		when(sessionRepository.loadMeta(SessionId.of("ses_1"))).thenReturn(Optional.of(mockSession()));
		when(mediaStoragePort.loadBytes(any(MediaRef.class), eq(SessionId.of("ses_1")))).thenReturn(image);
		webClient.get()
			.uri("/api/sessions/{sid}/media/{mediaId}", "ses_1", "media_abc123")
			.exchange()
			.expectStatus()
			.isOk()
			.expectHeader()
			.contentType(MediaType.IMAGE_JPEG)
			.expectBody(byte[].class)
			.isEqualTo(image);
	}

	/** 会话不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_session_not_found() {
		when(sessionRepository.loadMeta(SessionId.of("ses_x"))).thenReturn(Optional.empty());
		webClient.get()
			.uri("/api/sessions/{sid}/media/{mediaId}", "ses_x", "media_abc123")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** 非法 mediaId（非 media_ 前缀）应返回 400 + code=bad_request（无需会话校验先行） */
	@Test
	void should_return_400_when_media_id_invalid() {
		webClient.get()
			.uri("/api/sessions/{sid}/media/{mediaId}", "ses_1", "not_media_abc")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request");
	}

	/** 会话 ID 非 ses_ 前缀应返回 400（SessionId 构造器 IllegalArgumentException → BAD_REQUEST） */
	@Test
	void should_return_400_when_session_id_invalid() {
		webClient.get()
			.uri("/api/sessions/{sid}/media/{mediaId}", "bad-sid", "media_abc123")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request");
	}

	/** 仅为 200 用例提供 dummy Session 实例（控制器只判存在性，不读字段） */
	private static Session mockSession() {
		return mock(Session.class);
	}

}
