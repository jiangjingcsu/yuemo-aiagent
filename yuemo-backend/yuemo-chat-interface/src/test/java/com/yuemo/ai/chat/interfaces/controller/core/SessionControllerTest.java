package com.yuemo.ai.chat.interfaces.controller.core;

import java.time.Instant;
import java.util.List;

import com.yuemo.ai.chat.application.command.CreateSessionCommand;
import com.yuemo.ai.chat.application.result.ContextResult;
import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.PermissionMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import com.yuemo.ai.chat.interfaces.dto.SessionInfoResponse;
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
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * SessionController API 契约测试。
 * <p>
 * 验证 9 个会话管理端点（创建/列表/详情/上下文/压缩/删除/归档/恢复归档/切换权限模式）的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：8 个用例（每个端点至少 1 个）</li>
 * <li>反向：16 个用例（参数缺失/BusinessException/IllegalStateException/RuntimeException 等）</li>
 * </ul>
 * <p>
 * ponytail: CreateSessionRequest.workspaceId 上的 @NotBlank 校验失败时，WebFlux 抛
 * WebExchangeBindException（继承自 ServerWebInputException），被 handleMissingParam 捕获返回
 * PARAM_MISSING 而非 VALIDATION_ERROR，详见 SKILL.md 异常对照表补充说明。
 * </p>
 */
@WebFluxTest(controllers = SessionController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { SessionController.class, GlobalExceptionHandler.class })
class SessionControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	SessionApplicationService service;

	// ============ POST /api/session — 创建会话 ============

	/** POST /api/session 传合法 body 应返回 201 + SessionInfoResponse */
	@Test
	void should_return_201_with_session_info_when_create() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"default", false, ToolMode.ALL, now, now);
		when(service.createSession(any(CreateSessionCommand.class))).thenReturn(result);
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue(
					"{\"title\":\"测试会话\",\"workspaceId\":\"550e8400-e29b-41d4-a716-446655440000\",\"permissionMode\":\"default\"}")
			.exchange()
			.expectStatus()
			.isCreated()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("ses_1")
			.jsonPath("$.title")
			.isEqualTo("测试会话")
			.jsonPath("$.status")
			.isEqualTo("active")
			.jsonPath("$.workspaceId")
			.isEqualTo("550e8400-e29b-41d4-a716-446655440000");
	}

	/**
	 * POST /api/session 缺 permissionMode（前端必填，缺失即 400）应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * 与 workspaceId 的 @NotNull 校验同类：WebExchangeBindException 被 handleBadRequest 捕获为
	 * PARAM_MISSING。
	 * </p>
	 */
	@Test
	void should_return_400_when_create_permission_mode_missing() {
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"title\":\"测试\",\"workspaceId\":\"550e8400-e29b-41d4-a716-446655440000\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * POST /api/session 携带合法危险模式 bypass_permissions 应返回 201，且响应透传该权限模式。
	 * <p>
	 * 验证「以发送值创建领域对象」语义：后端接受前端草稿当前生效值，不因 DEFAULT 跳过逻辑而落到默认值。
	 * </p>
	 */
	@Test
	void should_return_201_with_bypass_permission_mode_when_create() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"bypass_permissions", false, ToolMode.ALL, now, now);
		when(service.createSession(any(CreateSessionCommand.class))).thenReturn(result);
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue(
					"{\"title\":\"测试\",\"workspaceId\":\"550e8400-e29b-41d4-a716-446655440000\",\"permissionMode\":\"bypass_permissions\"}")
			.exchange()
			.expectStatus()
			.isCreated()
			.expectBody()
			.jsonPath("$.permissionMode")
			.isEqualTo("bypass_permissions");
	}

	/**
	 * body 中 workspaceId 为空串触发 @NotBlank 校验失败，应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebExchangeBindException 继承自 ServerWebInputException，被 handleMissingParam
	 * 捕获，故返回 PARAM_MISSING 而非 VALIDATION_ERROR。
	 * </p>
	 */
	@Test
	void should_return_400_when_workspace_id_blank() {
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"title\":\"测试\",\"workspaceId\":\"\",\"permissionMode\":\"default\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** 空 body 应返回 400 + code=PARAM_MISSING（WebFlux 包装为 ServerWebInputException） */
	@Test
	void should_return_400_when_create_body_empty() {
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * service 抛 IllegalStateException（如未配置默认模型）应返回 500 + code=internal_error（兜底分支）。
	 * <p>
	 * ponytail: GlobalExceptionHandler 未单独处理
	 * IllegalStateException，走兜底 @ExceptionHandler(Exception.class) 返回 500
	 * internal_error。"未配置默认模型"语义上更适合 BusinessException(DEFAULT_MODEL_NOT_CONFIGURED)，
	 * 但此处验证现有兜底行为。
	 * </p>
	 */
	@Test
	void should_return_500_when_default_model_not_configured() {
		when(service.createSession(any(CreateSessionCommand.class)))
			.thenThrow(new IllegalStateException("未配置默认模型(defaultModel)"));
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue(
					"{\"title\":\"测试\",\"workspaceId\":\"550e8400-e29b-41d4-a716-446655440000\",\"permissionMode\":\"default\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_create_service_throws_unknown_exception() {
		when(service.createSession(any(CreateSessionCommand.class))).thenThrow(new RuntimeException("磁盘 IO 异常"));
		webClient.post()
			.uri("/api/session")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue(
					"{\"title\":\"测试\",\"workspaceId\":\"550e8400-e29b-41d4-a716-446655440000\",\"permissionMode\":\"default\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	// ============ GET /api/session — 列出会话 ============

	/** GET /api/session 传 workspaceId 应返回 200 + 非空会话列表 */
	@Test
	void should_return_200_with_list_when_list_sessions() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"default", false, ToolMode.ALL, now, now);
		when(service.listSessions(eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")), anyBoolean()))
			.thenReturn(List.of(result));
		webClient.get()
			.uri("/api/session?workspaceId={ws}", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(SessionInfoResponse.class)
			.hasSize(1);
	}

	/** GET /api/session 传 workspaceId 工作区无会话应返回 200 + 空列表 */
	@Test
	void should_return_200_with_empty_list_when_no_sessions() {
		when(service.listSessions(eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")), anyBoolean()))
			.thenReturn(List.of());
		webClient.get()
			.uri("/api/session?workspaceId={ws}", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(SessionInfoResponse.class)
			.hasSize(0);
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_list_workspace_id_missing() {
		webClient.get()
			.uri("/api/session")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** listSessions 时 workspace 不存在应返回 404 + code=workspace_not_found */
	@Test
	void should_return_404_when_list_workspace_not_found() {
		when(service.listSessions(eq(WorkspaceId.of("00000000-0000-0000-0000-000000000000")), anyBoolean()))
			.thenThrow(new BusinessException(AppError.WORKSPACE_NOT_FOUND, "00000000-0000-0000-0000-000000000000"));
		webClient.get()
			.uri("/api/session?workspaceId={ws}", "00000000-0000-0000-0000-000000000000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_workspace_not_found");
	}

	// ============ GET /api/session/{id} — 查询会话详情 ============

	/** GET /api/session/{id} 传合法 id+workspaceId 应返回 200 + SessionInfoResponse */
	@Test
	void should_return_200_with_session_info_when_get() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"default", false, ToolMode.ALL, now, now);
		when(service.getSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(result);
		webClient.get()
			.uri("/api/session/{id}?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("ses_1")
			.jsonPath("$.title")
			.isEqualTo("测试会话");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_get_workspace_id_missing() {
		webClient.get()
			.uri("/api/session/{id}", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** getSession 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_get_session_not_found() {
		when(service.getSession(SessionId.of("ses_x"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x"));
		webClient.get()
			.uri("/api/session/{id}?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	// ============ GET /api/session/{id}/context — 查询上下文 ============

	/** GET /api/session/{id}/context 传合法参数应返回 200 + ContextInfoResponse */
	@Test
	void should_return_200_with_context_info_when_get_context() {
		ContextResult result = new ContextResult(100L, 8000L, 128000L, 32000L, 5, null, null, 1, List.of(), List.of(),
				List.of(), List.of(), List.of(), null);
		when(service.getContextInfo(eq(SessionId.of("ses_1")),
				eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")), any()))
			.thenReturn(result);
		webClient.get()
			.uri("/api/session/{id}/context?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.estimatedTokens")
			.isEqualTo(100)
			.jsonPath("$.tokenThreshold")
			.isEqualTo(8000)
			.jsonPath("$.messageCount")
			.isEqualTo(5)
			.jsonPath("$.systemSections")
			.isArray()
			.jsonPath("$.messages")
			.isArray()
			.jsonPath("$.allowedTools")
			.isArray();
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_get_context_workspace_id_missing() {
		webClient.get()
			.uri("/api/session/{id}/context", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** getContextInfo 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_get_context_session_not_found() {
		when(service.getContextInfo(eq(SessionId.of("ses_x")),
				eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")), any()))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x"));
		webClient.get()
			.uri("/api/session/{id}/context?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	// ============ POST /api/session/{id}/compact — 手动压缩 ============

	/** POST /api/session/{id}/compact 正常应返回 200 OK（void 返回，无 body） */
	@Test
	void should_return_200_when_compact() {
		doNothing().when(service)
			.compactSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.post()
			.uri("/api/session/{id}/compact?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk();
	}

	/** compact 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_compact_session_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x")).when(service)
			.compactSession(SessionId.of("ses_x"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.post()
			.uri("/api/session/{id}/compact?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/**
	 * compact 时 session busy（service 抛 IllegalStateException）应返回 500 +
	 * code=internal_error（兜底分支）。
	 * <p>
	 * ponytail: GlobalExceptionHandler 未单独处理 IllegalStateException，走兜底
	 * @ExceptionHandler(Exception.class) 返回 500 internal_error。SessionController 注释声称
	 * "由全局异常处理器转换为 409" 与实际实现不符——若需 409，应在 GlobalExceptionHandler 中添加
	 * IllegalStateException 处理器或在 service 层抛 BusinessException(SESSION_BUSY)。
	 * </p>
	 */
	@Test
	void should_return_500_when_compact_session_busy() {
		doThrow(new IllegalStateException("session busy: ses-1")).when(service)
			.compactSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.post()
			.uri("/api/session/{id}/compact?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_compact_workspace_id_missing() {
		webClient.post()
			.uri("/api/session/{id}/compact", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	// ============ DELETE /api/session/{id} — 删除会话 ============

	/** DELETE /api/session/{id} 正常应返回 204 NO CONTENT */
	@Test
	void should_return_204_when_delete() {
		doNothing().when(service)
			.deleteSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.delete()
			.uri("/api/session/{id}?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNoContent();
	}

	/** delete 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_delete_session_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x")).when(service)
			.deleteSession(SessionId.of("ses_x"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.delete()
			.uri("/api/session/{id}?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_delete_workspace_id_missing() {
		webClient.delete()
			.uri("/api/session/{id}", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	// ============ POST /api/session/{id}/archive — 归档 ============

	/** POST /api/session/{id}/archive 正常应返回 200 + SessionInfoResponse（status=archived） */
	@Test
	void should_return_200_with_archived_session_when_archive() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "archived",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"default", false, ToolMode.ALL, now, now);
		when(service.archiveSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(result);
		webClient.post()
			.uri("/api/session/{id}/archive?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("ses_1")
			.jsonPath("$.status")
			.isEqualTo("archived");
	}

	/** archive 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_archive_session_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x")).when(service)
			.archiveSession(SessionId.of("ses_x"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.post()
			.uri("/api/session/{id}/archive?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_archive_workspace_id_missing() {
		webClient.post()
			.uri("/api/session/{id}/archive", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	// ============ POST /api/session/{id}/unarchive — 恢复归档 ============

	/** POST /api/session/{id}/unarchive 正常应返回 200 + SessionInfoResponse（status=active） */
	@Test
	void should_return_200_with_unarchived_session_when_unarchive() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"default", false, ToolMode.ALL, now, now);
		when(service.unarchiveSession(SessionId.of("ses_1"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(result);
		webClient.post()
			.uri("/api/session/{id}/unarchive?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("ses_1")
			.jsonPath("$.status")
			.isEqualTo("active");
	}

	/** unarchive 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_unarchive_session_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x")).when(service)
			.unarchiveSession(SessionId.of("ses_x"), WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		webClient.post()
			.uri("/api/session/{id}/unarchive?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_unarchive_workspace_id_missing() {
		webClient.post()
			.uri("/api/session/{id}/unarchive", "ses_1")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	// ============ PUT /api/session/{id}/permission-mode — 切换权限模式 ============

	/**
	 * PUT /api/session/{id}/permission-mode 切换到 plan 模式应返回 200 +
	 * SessionInfoResponse（permissionMode=plan）。
	 * <p>
	 * 正向用例：覆盖合法 code（plan）、service 正常返回的场景，验证响应体透传 permissionMode 字段。
	 * </p>
	 */
	@Test
	void should_return_200_with_plan_mode_when_switch_permission_mode() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"plan", false, ToolMode.ALL, now, now);
		when(service.switchPermissionMode(eq(SessionId.of("ses_1")), eq(PermissionMode.PLAN),
				eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"))))
			.thenReturn(result);
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"plan\"}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("ses_1")
			.jsonPath("$.permissionMode")
			.isEqualTo("plan");
	}

	/**
	 * PUT /api/session/{id}/permission-mode 切换到 bypass_permissions 模式应返回 200。
	 * <p>
	 * 正向用例：覆盖危险模式 bypass_permissions，验证所有合法 code 都能正常透传。
	 * </p>
	 */
	@Test
	void should_return_200_with_bypass_mode_when_switch_to_bypass_permissions() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		SessionResult result = new SessionResult(SessionId.of("ses_1"), "测试会话", "active",
				WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "/tmp/test", "default", "openai", "gpt-4",
				"bypass_permissions", false, ToolMode.ALL, now, now);
		when(service.switchPermissionMode(eq(SessionId.of("ses_1")), eq(PermissionMode.BYPASS_PERMISSIONS),
				eq(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"))))
			.thenReturn(result);
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"bypass_permissions\"}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.permissionMode")
			.isEqualTo("bypass_permissions");
	}

	/** 空 body 应返回 400 + code=PARAM_MISSING（WebFlux 包装为 ServerWebInputException） */
	@Test
	void should_return_400_when_switch_permission_mode_body_empty() {
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * body 中 permissionMode 为 null 触发 @NotNull 校验失败，应返回 400 + code=PARAM_MISSING。
	 * <p>
	 * ponytail: WebExchangeBindException 继承自 ServerWebInputException，被 handleBadRequest
	 * 捕获为 PARAM_MISSING（与 CreateSessionRequest.workspaceId="" 同类行为，详见类注释）。
	 * </p>
	 */
	@Test
	void should_return_400_when_switch_permission_mode_null() {
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":null}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * body 中 permissionMode code 非法（如 "invalid_mode"）应返回 400。
	 * <p>
	 * Jackson 通过 PermissionMode.fromCode 反序列化抛 IllegalArgumentException，WebFlux 包装为
	 * ServerWebInputException → PARAM_MISSING（对齐 PermissionControllerTest 中
	 * PermissionEffect 非法 code 的同类行为）。
	 * </p>
	 */
	@Test
	void should_return_400_when_switch_permission_mode_invalid_code() {
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"invalid_mode\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** 缺 workspaceId query 参数应返回 400 + code=PARAM_MISSING */
	@Test
	void should_return_400_when_switch_permission_mode_workspace_id_missing() {
		webClient.put()
			.uri("/api/session/{id}/permission-mode", "ses_1")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"plan\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** switchPermissionMode 时 session 不存在应返回 404 + code=session_not_found */
	@Test
	void should_return_404_when_switch_permission_mode_session_not_found() {
		when(service.switchPermissionMode(eq(SessionId.of("ses_x")), any(PermissionMode.class), any(WorkspaceId.class)))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "ses_x"));
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_x", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"plan\"}")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** switchPermissionMode 时 workspace 不存在应返回 404 + code=workspace_not_found */
	@Test
	void should_return_404_when_switch_permission_mode_workspace_not_found() {
		when(service.switchPermissionMode(eq(SessionId.of("ses_1")), any(PermissionMode.class),
				eq(WorkspaceId.of("00000000-0000-0000-0000-000000000000"))))
			.thenThrow(new BusinessException(AppError.WORKSPACE_NOT_FOUND, "00000000-0000-0000-0000-000000000000"));
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "00000000-0000-0000-0000-000000000000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"plan\"}")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_workspace_not_found");
	}

	/**
	 * switchPermissionMode 时 session 非 ACTIVE（如 archived）应返回 409 +
	 * code=session_not_active。
	 * <p>
	 * Session.switchPermissionMode 内部调用 ensureActive，非 ACTIVE 抛
	 * BusinessException(SESSION_NOT_ACTIVE)，由 GlobalExceptionHandler 翻译为 409。
	 * </p>
	 */
	@Test
	void should_return_409_when_switch_permission_mode_session_not_active() {
		when(service.switchPermissionMode(eq(SessionId.of("ses_1")), any(PermissionMode.class), any(WorkspaceId.class)))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_ACTIVE, "archived"));
		webClient.put()
			.uri("/api/session/{id}/permission-mode?workspaceId={ws}", "ses_1", "550e8400-e29b-41d4-a716-446655440000")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"permissionMode\":\"plan\"}")
			.exchange()
			.expectStatus()
			.is4xxClientError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_active");
	}

}
