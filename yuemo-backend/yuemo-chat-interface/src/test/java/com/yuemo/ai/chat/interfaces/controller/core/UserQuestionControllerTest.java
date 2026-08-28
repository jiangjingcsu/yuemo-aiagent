package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.service.UserQuestionApplicationService;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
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
import static org.mockito.Mockito.when;

/**
 * UserQuestionController API 契约测试。
 * <p>
 * 验证 POST /api/session/{id}/questions/{askId}/resolve 接口。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：合法 body（answers 含一个 question→option 映射）→ 200 + resolved=true</li>
 * <li>正向：合法 body 但 askId 已超时/不存在 → 200 + resolved=false</li>
 * <li>反向：空 body → 400 PARAM_MISSING</li>
 * <li>反向：非法 JSON → 400 PARAM_MISSING</li>
 * <li>反向：service 抛 IllegalArgumentException → 400 BAD_REQUEST</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR</li>
 * </ul>
 * <p>
 * ponytail: UserQuestionResolveRequest.answers 标注了 @NotNull，理论上传 {"answers":null} 会触发
 * MethodArgumentNotValidException → VALIDATION_ERROR 路径， 但任务用例未要求覆盖，故不单独构造；如需新增可直接添加
 * body={"answers":null} 用例。
 * </p>
 */
@WebFluxTest(controllers = UserQuestionController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { UserQuestionController.class, GlobalExceptionHandler.class })
class UserQuestionControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	UserQuestionApplicationService userQuestionApplicationService;

	/** 正向：合法 body 应返回 200 + resolved=true（askId 命中并唤醒阻塞线程） */
	@Test
	void should_return_200_with_resolved_true_when_answers_valid() {
		when(userQuestionApplicationService.resolveUserQuestion(any(AskId.class), any())).thenReturn(true);
		webClient.post()
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"answers\":{\"你用哪个模型\":\"GPT-4\"}}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.askId")
			.isEqualTo("ask_1")
			.jsonPath("$.resolved")
			.isEqualTo(true);
	}

	/** 正向：合法 body 但 askId 已超时/不存在应返回 200 + resolved=false */
	@Test
	void should_return_200_with_resolved_false_when_ask_id_expired() {
		when(userQuestionApplicationService.resolveUserQuestion(any(AskId.class), any())).thenReturn(false);
		webClient.post()
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_expired")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"answers\":{\"你用哪个模型\":\"GPT-4\"}}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.askId")
			.isEqualTo("ask_expired")
			.jsonPath("$.resolved")
			.isEqualTo(false);
	}

	/**
	 * 空 body 应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebFlux 把 body 缺失/格式错误都包装为 ServerWebInputException（cause 才是
	 * HttpMessageNotReadableException），@ExceptionHandler 按异常类型本身匹配， 故映射到 PARAM_MISSING 而非
	 * JSON_PARSE_ERROR。后续如需区分，需在 GlobalExceptionHandler 内检查 cause 类型。
	 * </p>
	 */
	@Test
	void should_return_400_when_body_empty() {
		webClient.post()
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_1")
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
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{not a valid json")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** service 抛 IllegalArgumentException 应返回 400 + code=BAD_REQUEST */
	@Test
	void should_return_400_when_service_throws_illegal_argument() {
		when(userQuestionApplicationService.resolveUserQuestion(any(AskId.class), any()))
			.thenThrow(new IllegalArgumentException("answers 不能为空"));
		webClient.post()
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"answers\":{\"你用哪个模型\":\"GPT-4\"}}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(userQuestionApplicationService.resolveUserQuestion(any(AskId.class), any()))
			.thenThrow(new RuntimeException("Coordinator 唤醒失败"));
		webClient.post()
			.uri("/api/session/{id}/questions/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"answers\":{\"你用哪个模型\":\"GPT-4\"}}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
