package com.yuemo.ai.chat.interfaces.controller.core;

import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * PermissionController API 契约测试。
 * <p>
 * 验证 POST /api/session/{id}/permission/{askId}/resolve 接口。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：合法 body（allow/deny、remember true/false）→ 200 + resolved=true</li>
 * <li>正向：service 返回 false（askId 已超时或不存在）→ 200 + resolved=false</li>
 * <li>反向：空 body / 非法 JSON → 400 PARAM_MISSING</li>
 * <li>反向：service 抛 IllegalArgumentException → 400 BAD_REQUEST</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR</li>
 * </ul>
 * <p>
 * ponytail: PermissionResolveRequest 字段无 @NotNull 等校验注解，故不测 VALIDATION_ERROR 路径；
 * PermissionEffect 枚举值非法会在反序列化阶段抛 IAE 并被 WebFlux 包装为 ServerWebInputException →
 * PARAM_MISSING，与"非法 JSON"路径同码，不单独构造 decision=invalid 用例。
 * </p>
 */
@WebFluxTest(controllers = PermissionController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { PermissionController.class, GlobalExceptionHandler.class })
class PermissionControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	PermissionApplicationService permissionApplicationService;

	/** 正向：合法 body（allow + remember=false）应返回 200 + resolved=true */
	@Test
	void should_return_200_when_allow_and_not_remember() {
		when(permissionApplicationService.resolvePermission(eq(AskId.of("ask_1")), eq(PermissionEffect.ALLOW),
				eq(false)))
			.thenReturn(true);
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"decision\":\"allow\",\"remember\":false}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.askId")
			.isEqualTo("ask_1")
			.jsonPath("$.resolved")
			.isEqualTo(true);
	}

	/** 正向：合法 body（deny + remember=true）应返回 200 + resolved=true */
	@Test
	void should_return_200_when_deny_and_remember() {
		when(permissionApplicationService.resolvePermission(eq(AskId.of("ask_2")), eq(PermissionEffect.DENY), eq(true)))
			.thenReturn(true);
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask_2")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"decision\":\"deny\",\"remember\":true}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.askId")
			.isEqualTo("ask_2")
			.jsonPath("$.resolved")
			.isEqualTo(true);
	}

	/** 正向：service 返回 false（askId 已超时或不存在）应返回 200 + resolved=false */
	@Test
	void should_return_200_with_resolved_false_when_ask_id_timeout() {
		when(permissionApplicationService.resolvePermission(eq(AskId.of("ask_stale")), eq(PermissionEffect.ALLOW),
				eq(false)))
			.thenReturn(false);
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask_stale")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"decision\":\"allow\",\"remember\":false}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.askId")
			.isEqualTo("ask_stale")
			.jsonPath("$.resolved")
			.isEqualTo(false);
	}

	/**
	 * 空 body 应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebFlux 把 body 缺失包装为 ServerWebInputException（cause 为
	 * HttpMessageNotReadableException），@ExceptionHandler 按异常类型本身匹配， 故落到 PARAM_MISSING 而非
	 * JSON_PARSE_ERROR。后续如需区分，需在 GlobalExceptionHandler 内检查 cause 类型。
	 * </p>
	 */
	@Test
	void should_return_400_when_body_empty() {
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask-1")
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
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask-1")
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
		when(permissionApplicationService.resolvePermission(any(AskId.class), eq(PermissionEffect.ALLOW), anyBoolean()))
			.thenThrow(new IllegalArgumentException("无效的 askId"));
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"decision\":\"allow\",\"remember\":false}")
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
		when(permissionApplicationService.resolvePermission(any(AskId.class), eq(PermissionEffect.ALLOW), anyBoolean()))
			.thenThrow(new RuntimeException("唤醒线程失败"));
		webClient.post()
			.uri("/api/session/{id}/permission/{askId}/resolve", "ses-1", "ask_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"decision\":\"allow\",\"remember\":false}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
