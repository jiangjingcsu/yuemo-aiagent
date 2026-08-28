package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.command.CreateWorkspaceCommand;
import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.result.WorkspaceSummaryResult;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import com.yuemo.ai.chat.interfaces.dto.WorkspaceResponse;
import com.yuemo.ai.chat.interfaces.dto.WorkspaceSummaryResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * WorkspaceController API 契约测试。
 * <p>
 * 验证 4 个工作区端点（创建/列表/删除/切换）的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：5 个用例（list 含非空与空列表两种）</li>
 * <li>反向：6 个用例（空 body/非法
 * JSON/BusinessException(WORKSPACE_NOT_FOUND)/IllegalArgumentException/RuntimeException）</li>
 * </ul>
 * <p>
 * ponytail: WorkspaceId.of 内部调用 UUID.fromString，反向 BusinessException(WORKSPACE_NOT_FOUND)
 * 用例必须传合法 UUID 字符串才能穿透到 service 层；非法 UUID 格式会在 Controller 内抛 IllegalArgumentException， 走
 * BAD_REQUEST 分支，不在本测试范围。
 * </p>
 */
@WebFluxTest(controllers = WorkspaceController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { WorkspaceController.class, GlobalExceptionHandler.class })
class WorkspaceControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	WorkspaceApplicationService service;

	/** POST /api/workspaces 应返回 201 + WorkspaceResponse */
	@Test
	void should_create_workspace_with_201() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		WorkspaceResult result = new WorkspaceResult(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "测试工作区",
				"/tmp/test", now, now);
		when(service.createWorkspace(any(CreateWorkspaceCommand.class))).thenReturn(result);
		webClient.post()
			.uri("/api/workspaces")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"name\":\"测试工作区\",\"cwd\":\"/tmp/test\"}")
			.exchange()
			.expectStatus()
			.isCreated()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("550e8400-e29b-41d4-a716-446655440000")
			.jsonPath("$.name")
			.isEqualTo("测试工作区")
			.jsonPath("$.cwd")
			.isEqualTo("/tmp/test");
	}

	/** GET /api/workspaces 应返回 200 + 非空列表 */
	@Test
	void should_list_workspaces_with_non_empty() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		WorkspaceResult result = new WorkspaceResult(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "测试工作区",
				"/tmp/test", now, now);
		when(service.listWorkspaces()).thenReturn(List.of(result));
		webClient.get()
			.uri("/api/workspaces")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(WorkspaceResponse.class)
			.hasSize(1);
	}

	/** GET /api/workspaces 应返回 200 + 空列表 */
	@Test
	void should_list_workspaces_with_empty() {
		when(service.listWorkspaces()).thenReturn(List.of());
		webClient.get()
			.uri("/api/workspaces")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(WorkspaceResponse.class)
			.hasSize(0);
	}

	/** GET /api/workspaces/summary 应返回 200 + 含 sessionCount 的摘要列表 */
	@Test
	void should_summary_workspaces_with_session_count() {
		WorkspaceSummaryResult summary = new WorkspaceSummaryResult("550e8400-e29b-41d4-a716-446655440000", "测试工作区",
				"/tmp/test", 5L);
		when(service.listWorkspaceSummary()).thenReturn(List.of(summary));
		webClient.get()
			.uri("/api/workspaces/summary")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(WorkspaceSummaryResponse.class)
			.hasSize(1)
			.contains(new WorkspaceSummaryResponse("550e8400-e29b-41d4-a716-446655440000", "测试工作区", "/tmp/test", 5L));
	}

	/** GET /api/workspaces/summary 无工作区时应返回 200 + 空列表 */
	@Test
	void should_summary_workspaces_with_empty() {
		when(service.listWorkspaceSummary()).thenReturn(List.of());
		webClient.get()
			.uri("/api/workspaces/summary")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(WorkspaceSummaryResponse.class)
			.hasSize(0);
	}

	/** DELETE /api/workspaces/{id} 应返回 204 */
	@Test
	void should_delete_workspace_with_204() {
		doNothing().when(service).deleteWorkspace(any());
		webClient.delete()
			.uri("/api/workspaces/{id}", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNoContent();
	}

	/** POST /api/workspaces/{id}/switch 应返回 200 + WorkspaceResponse */
	@Test
	void should_switch_workspace_with_200() {
		Instant now = Instant.parse("2025-01-01T00:00:00Z");
		WorkspaceResult result = new WorkspaceResult(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"), "测试工作区",
				"/tmp/test", now, now);
		when(service.switchWorkspace(any())).thenReturn(result);
		webClient.post()
			.uri("/api/workspaces/{id}/switch", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.id")
			.isEqualTo("550e8400-e29b-41d4-a716-446655440000")
			.jsonPath("$.name")
			.isEqualTo("测试工作区");
	}

	/**
	 * POST /api/workspaces 空 body 应返回 400 PARAM_MISSING。
	 * <p>
	 * ponytail: WebFlux 中 body 缺失会被包装为 ServerWebInputException（而非
	 * HttpMessageNotReadableException），GlobalExceptionHandler 按 e.getClass() 匹配（不递归
	 * cause）， 故走 PARAM_MISSING 分支而非 JSON_PARSE_ERROR，详见 SKILL.md 中的坑说明。
	 * </p>
	 */
	@Test
	void should_return_400_when_create_with_empty_body() {
		webClient.post()
			.uri("/api/workspaces")
			.contentType(MediaType.APPLICATION_JSON)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * POST /api/workspaces 非法 JSON 应返回 400 PARAM_MISSING（注意不是 JSON_PARSE_ERROR）。
	 * <p>
	 * ponytail: WebFlux 中 HttpMessageNotReadableException 被 ServerWebInputException 包装，
	 * GlobalExceptionHandler 按 e.getClass() 匹配（不递归 cause），故走 PARAM_MISSING 分支。
	 * </p>
	 */
	@Test
	void should_return_400_when_create_with_invalid_json() {
		webClient.post()
			.uri("/api/workspaces")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{invalid json")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/**
	 * DELETE /api/workspaces/{id} service 抛 BusinessException(WORKSPACE_NOT_FOUND) 应返回
	 * 404 NOT_FOUND
	 */
	@Test
	void should_return_404_when_delete_non_existent() {
		doThrow(new BusinessException(AppError.WORKSPACE_NOT_FOUND, "550e8400-e29b-41d4-a716-446655440000"))
			.when(service)
			.deleteWorkspace(any());
		webClient.delete()
			.uri("/api/workspaces/{id}", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_workspace_not_found");
	}

	/**
	 * POST /api/workspaces/{id}/switch service 抛 BusinessException(WORKSPACE_NOT_FOUND)
	 * 应返回 404 NOT_FOUND
	 */
	@Test
	void should_return_404_when_switch_non_existent() {
		doThrow(new BusinessException(AppError.WORKSPACE_NOT_FOUND, "550e8400-e29b-41d4-a716-446655440000"))
			.when(service)
			.switchWorkspace(any());
		webClient.post()
			.uri("/api/workspaces/{id}/switch", "550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_workspace_not_found");
	}

	/** POST /api/workspaces service 抛 IllegalArgumentException 应返回 400 BAD_REQUEST */
	@Test
	void should_return_400_when_service_throws_illegal_argument() {
		when(service.createWorkspace(any(CreateWorkspaceCommand.class)))
			.thenThrow(new IllegalArgumentException("cwd 路径不合法"));
		webClient.post()
			.uri("/api/workspaces")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"name\":\"测试工作区\",\"cwd\":\"/tmp/test\"}")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request")
			.jsonPath("$.message")
			.isEqualTo("请求参数错误: cwd 路径不合法");
	}

	/** POST /api/workspaces service 抛 RuntimeException 应返回 500 INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.createWorkspace(any(CreateWorkspaceCommand.class))).thenThrow(new RuntimeException("磁盘 IO 异常"));
		webClient.post()
			.uri("/api/workspaces")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"name\":\"测试工作区\",\"cwd\":\"/tmp/test\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
