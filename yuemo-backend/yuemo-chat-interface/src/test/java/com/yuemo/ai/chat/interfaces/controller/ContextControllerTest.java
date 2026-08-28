package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.result.AppContextResult;
import com.yuemo.ai.chat.application.service.ContextApplicationService;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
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
 * ContextController API 契约测试。
 * <p>
 * 验证 GET /api/context 与 PATCH /api/context 接口。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：GET 返回完整上下文；PATCH 部分更新返回新值</li>
 * <li>反向：PATCH 空 body / JSON 格式错误 → 400 PARAM_MISSING；service 抛 RuntimeException →
 * 500</li>
 * </ul>
 * <p>
 * ponytail: UpdateContextRequest 无字段级校验注解（部分更新语义：null 表示不更新），故不测 VALIDATION_ERROR 路径，只测
 * PARAM_MISSING 路径。
 * </p>
 */
@WebFluxTest(controllers = ContextController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { ContextController.class, GlobalExceptionHandler.class })
class ContextControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	ContextApplicationService service;

	/** GET /api/context 应返回 200 + 完整上下文字段 */
	@Test
	void should_return_context_on_get() {
		when(service.getContext()).thenReturn(new AppContextResult("/home/user/project",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), SessionId.of("ses_1")));
		webClient.get()
			.uri("/api/context")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.lastCwd")
			.isEqualTo("/home/user/project")
			.jsonPath("$.currentWorkspaceId")
			.isEqualTo("550e8400-e29b-41d4-a716-446655440000")
			.jsonPath("$.currentSessionId")
			.isEqualTo("ses_1");
	}

	/** PATCH /api/context 传完整 body 应返回 200 + 更新后的上下文 */
	@Test
	void should_update_context_on_patch() {
		when(service.updateContext(any())).thenReturn(new AppContextResult("/new/path",
				WorkspaceId.of("660e8400-e29b-41d4-a716-446655440000"), SessionId.of("ses_2")));
		webClient.patch()
			.uri("/api/context")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"lastCwd\":\"/new/path\"}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.lastCwd")
			.isEqualTo("/new/path")
			.jsonPath("$.currentWorkspaceId")
			.isEqualTo("660e8400-e29b-41d4-a716-446655440000");
	}

	/**
	 * PATCH /api/context 传空 body 应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebFlux 把 body 缺失/格式错误都包装为 ServerWebInputException（cause 才是
	 * HttpMessageNotReadableException），@ExceptionHandler 按异常类型本身匹配， 故两个场景都映射到
	 * PARAM_MISSING 而非 JSON_PARSE_ERROR。后续如需区分，需在 GlobalExceptionHandler 内检查 cause 类型。
	 * </p>
	 */
	@Test
	void should_return_400_when_patch_body_empty() {
		webClient.patch()
			.uri("/api/context")
			.contentType(MediaType.APPLICATION_JSON)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * PATCH /api/context 传非法 JSON 应返回 400 + code=PARAM_MISSING（同上原因，WebFlux 包装为
	 * ServerWebInputException）。
	 */
	@Test
	void should_return_400_when_patch_body_invalid_json() {
		webClient.patch()
			.uri("/api/context")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{not a valid json")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.getContext()).thenThrow(new RuntimeException("磁盘读取失败"));
		webClient.get()
			.uri("/api/context")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
