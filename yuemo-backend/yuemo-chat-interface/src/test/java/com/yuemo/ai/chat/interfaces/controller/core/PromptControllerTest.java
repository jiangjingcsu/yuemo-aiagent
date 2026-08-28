package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.command.AdmitPromptCommand;
import com.yuemo.ai.chat.application.result.AdmittedResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * PromptController API 契约测试。
 * <p>
 * 验证 POST /api/session/{id}/prompt 与 POST /api/session/{id}/prompt/interrupt 两个接口。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向 admit：合法 body → 202 ACCEPTED + AdmitPromptResponse（含 messageId）</li>
 * <li>反向 admit：空 body / 非法 JSON → 400 PARAM_MISSING； prompt 为空串触发 @NotBlank → 400
 * PARAM_MISSING（WebExchangeBindException 继承 ServerWebInputException，被 handleMissingParam
 * 捕获）；service 抛 BusinessException(SESSION_NOT_FOUND) → 404； service 抛
 * IllegalStateException → 409 CONFLICT；service 抛 RuntimeException → 500</li>
 * <li>正向 interrupt：返回 204 NO CONTENT</li>
 * <li>反向 interrupt：service 抛 BusinessException(SESSION_NOT_FOUND) → 404；service 抛
 * RuntimeException → 500</li>
 * </ul>
 * <p>
 * ponytail: WebFlux 中 @RequestBody 收到空 body 或非法 JSON 时， HttpMessageNotReadableException
 * 会被包装为 ServerWebInputException，@ExceptionHandler 按异常类型本身匹配（不递归 cause）， 故两个场景都映射到
 * PARAM_MISSING 而非 JSON_PARSE_ERROR。后续如需区分，需在 GlobalExceptionHandler 内检查 cause 类型。
 * </p>
 */
@WebFluxTest(controllers = PromptController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { PromptController.class, GlobalExceptionHandler.class })
class PromptControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	SessionApplicationService service;

	/** POST /api/session/{id}/prompt 传合法 body 应返回 202 + messageId */
	@Test
	void should_return_202_with_message_id_when_admit_prompt() {
		when(service.admitPrompt(eq(SessionId.of("ses_1")), any(AdmitPromptCommand.class)))
			.thenReturn(new AdmittedResult(PromptMessageId.of("msg_001")));
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"prompt\":\"hello\"}")
			.exchange()
			.expectStatus()
			.isAccepted()
			.expectBody()
			.jsonPath("$.messageId")
			.isEqualTo("msg_001");
	}

	/**
	 * 空 body 应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebFlux 把 body 缺失包装为 ServerWebInputException（cause 才是
	 * HttpMessageNotReadableException），@ExceptionHandler 按异常类型本身匹配， 故映射到 PARAM_MISSING 而非
	 * JSON_PARSE_ERROR。
	 * </p>
	 */
	@Test
	void should_return_400_when_body_empty() {
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * 非法 JSON 应返回 400 + code=PARAM_MISSING（同上原因，WebFlux 包装为 ServerWebInputException）。
	 */
	@Test
	void should_return_400_when_body_invalid_json() {
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{not a valid json")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * body 中 prompt 为空串触发 @NotBlank 校验失败，应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebExchangeBindException 继承自 ServerWebInputException（不是
	 * MethodArgumentNotValidException），@ExceptionHandler 按异常类型本身匹配， 故被 handleMissingParam
	 * 捕获返回 PARAM_MISSING 而非 VALIDATION_ERROR。 后续若需区分校验失败与参数缺失， 需在 GlobalExceptionHandler
	 * 内单独处理 WebExchangeBindException。
	 * </p>
	 */
	@Test
	void should_return_400_when_prompt_blank() {
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"prompt\":\"\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * service 抛 BusinessException(SESSION_NOT_FOUND)（sessionId 不存在）应返回 404 +
	 * code=session_not_found
	 */
	@Test
	void should_return_404_when_session_not_found() {
		when(service.admitPrompt(eq(SessionId.of("ses_x")), any(AdmitPromptCommand.class)))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x"));
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_x")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"prompt\":\"hello\"}")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/**
	 * admitPrompt 时 session busy（service 抛 IllegalStateException）应返回 500 +
	 * code=internal_error（兜底分支）。
	 * <p>
	 * ponytail: GlobalExceptionHandler 未单独处理 IllegalStateException，走兜底
	 * @ExceptionHandler(Exception.class) 返回 500 internal_error。若需 409 CONFLICT， 应在
	 * GlobalExceptionHandler 中添加 IllegalStateException 处理器或在 service 层抛
	 * BusinessException(SESSION_BUSY)。
	 * </p>
	 */
	@Test
	void should_return_500_when_session_busy() {
		when(service.admitPrompt(eq(SessionId.of("ses_1")), any(AdmitPromptCommand.class)))
			.thenThrow(new IllegalStateException("session busy: ses_1"));
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"prompt\":\"hello\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.admitPrompt(eq(SessionId.of("ses_1")), any(AdmitPromptCommand.class)))
			.thenThrow(new RuntimeException("磁盘读取失败"));
		webClient.post()
			.uri("/api/session/{id}/prompt", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"prompt\":\"hello\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	/** POST /api/session/{id}/prompt/interrupt 正常应返回 204 NO CONTENT */
	@Test
	void should_return_204_when_interrupt() {
		webClient.post().uri("/api/session/{id}/prompt/interrupt", "ses_1").exchange().expectStatus().isNoContent();
	}

	/**
	 * interrupt 时 service 抛 BusinessException(SESSION_NOT_FOUND) 应返回 404 +
	 * code=session_not_found
	 */
	@Test
	void should_return_404_when_interrupt_session_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x")).when(service)
			.interrupt(SessionId.of("ses_x"));
		webClient.post()
			.uri("/api/session/{id}/prompt/interrupt", "ses_x")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** interrupt 时 service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR */
	@Test
	void should_return_500_when_interrupt_service_throws_unknown_exception() {
		doThrow(new RuntimeException("内部错误")).when(service).interrupt(SessionId.of("ses_1"));
		webClient.post()
			.uri("/api/session/{id}/prompt/interrupt", "ses_1")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
