package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;

import com.yuemo.ai.chat.application.result.TurnListResult;
import com.yuemo.ai.chat.application.result.TurnMutationResult;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.TurnPage;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * TurnController API 契约测试。
 * <p>
 * 验证 3 个 turn 端点（分页查询 / 删除 / 回退）的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：5 个用例（GET 含显式游标 / GET 默认参数 / GET 空列表 / DELETE 200 / rollback 200）</li>
 * <li>反向：5 个用例（缺
 * workspaceId→400；BusinessException(SESSION_NOT_FOUND)→404；IllegalArgumentException→400；
 * rollback BusinessException(SESSION_NOT_FOUND)→404；rollback RuntimeException→500）</li>
 * </ul>
 * <p>
 * ponytail: TurnController 类上 @Validated + @Min/@Max 校验失败抛 ConstraintViolationException，
 * GlobalExceptionHandler 未专门处理此异常会走兜底 500 INTERNAL_ERROR，故不测 limit=0/51 的反向用例。 如需补测需先在
 * GlobalExceptionHandler 中增加 ConstraintViolationException 的 @ExceptionHandler。
 * </p>
 */
@WebFluxTest(controllers = TurnController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { TurnController.class, GlobalExceptionHandler.class })
class TurnControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	SessionApplicationService applicationService;

	// SessionId.of() 要求 "ses_" 前缀；WorkspaceId.of() 要求 UUID 格式；TurnId.of() 要求 "turn_" 前缀
	private static final String SESSION_ID = "ses_001";

	private static final String WORKSPACE_ID = "660e8400-e29b-41d4-a716-446655440000";

	private static final String TURN_ID = "turn_001";

	/** GET 显式传 before 游标 + limit=10，应返回 200 + TurnListResponse（含 turns 列表） */
	@Test
	void should_list_turns_with_explicit_cursor_and_limit() {
		TurnPage.Turn turn = new TurnPage.Turn(TurnId.of(TURN_ID), null, null, List.of(), 5L);
		TurnListResult result = new TurnListResult(List.of(turn), TurnId.of("turn_000"), 1L);
		when(applicationService.listTurns(eq(SessionId.of(SESSION_ID)), eq(WorkspaceId.of(WORKSPACE_ID)),
				eq(TurnId.of("turn_002")), eq(10)))
			.thenReturn(result);
		webClient.get()
			.uri("/api/session/{id}/turn?workspaceId={ws}&before={before}&limit={limit}", SESSION_ID, WORKSPACE_ID,
					"turn_002", 10)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.turns")
			.isArray()
			.jsonPath("$.turns[0].turnId")
			.isEqualTo(TURN_ID)
			.jsonPath("$.turns[0].lastSeq")
			.isEqualTo(5)
			.jsonPath("$.nextCursor")
			.isEqualTo("turn_000")
			.jsonPath("$.totalTurns")
			.isEqualTo(1);
	}

	/** GET 默认参数（before=null + limit=20），应返回 200 + TurnListResponse */
	@Test
	void should_list_turns_with_default_limit_and_no_cursor() {
		TurnPage.Turn turn = new TurnPage.Turn(TurnId.of(TURN_ID), null, null, List.of(), 1L);
		TurnListResult result = new TurnListResult(List.of(turn), null, 1L);
		// 用 isNull() + eq(20) 显式校验 Controller 把默认值正确传入 service
		when(applicationService.listTurns(eq(SessionId.of(SESSION_ID)), eq(WorkspaceId.of(WORKSPACE_ID)), isNull(),
				eq(20)))
			.thenReturn(result);
		webClient.get()
			.uri("/api/session/{id}/turn?workspaceId={ws}", SESSION_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.turns[0].turnId")
			.isEqualTo(TURN_ID)
			.jsonPath("$.nextCursor")
			.isEqualTo(null);
	}

	/** GET 空列表场景，应返回 200 + 空 turns 数组 + nextCursor=null */
	@Test
	void should_list_turns_with_empty_result() {
		TurnListResult result = new TurnListResult(List.of(), null, 0L);
		when(applicationService.listTurns(any(), any(), any(), anyInt())).thenReturn(result);
		webClient.get()
			.uri("/api/session/{id}/turn?workspaceId={ws}", SESSION_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.turns")
			.isArray()
			.jsonPath("$.turns.length()")
			.isEqualTo(0)
			.jsonPath("$.nextCursor")
			.isEqualTo(null);
	}

	/** GET 缺 workspaceId 必填参数，应返回 400 PARAM_MISSING */
	@Test
	void should_return_400_when_workspace_id_missing() {
		webClient.get()
			.uri("/api/session/{id}/turn", SESSION_ID)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** DELETE 应返回删除结果与剩余 turn 数（200 OK + body） */
	@Test
	void should_delete_turn_and_return_remaining_turns() {
		when(applicationService.deleteTurn(any(), any(), any())).thenReturn(new TurnMutationResult(3, 5));
		webClient.delete()
			.uri("/api/session/{id}/turn/{turnId}?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.deleted")
			.isEqualTo(3)
			.jsonPath("$.remainingTurns")
			.isEqualTo(5);
	}

	/**
	 * DELETE service 抛 BusinessException(SESSION_NOT_FOUND)（turnId 不存在），应返回 404 NOT_FOUND
	 */
	@Test
	void should_return_404_when_delete_non_existent_turn() {
		when(applicationService.deleteTurn(any(), any(), any()))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, TURN_ID));
		webClient.delete()
			.uri("/api/session/{id}/turn/{turnId}?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** DELETE service 抛 IllegalArgumentException，应返回 400 BAD_REQUEST */
	@Test
	void should_return_400_when_delete_with_illegal_argument() {
		when(applicationService.deleteTurn(any(), any(), any())).thenThrow(new IllegalArgumentException("turnId 非法"));
		webClient.delete()
			.uri("/api/session/{id}/turn/{turnId}?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request");
	}

	/** POST rollback 应返回删除结果与剩余 turn 数（200 OK + body） */
	@Test
	void should_rollback_turn_and_return_remaining_turns() {
		when(applicationService.rollbackToTurn(any(), any(), any())).thenReturn(new TurnMutationResult(3, 5));
		webClient.post()
			.uri("/api/session/{id}/turn/{turnId}/rollback?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.deleted")
			.isEqualTo(3)
			.jsonPath("$.remainingTurns")
			.isEqualTo(5);
	}

	/** POST rollback service 抛 BusinessException(SESSION_NOT_FOUND)，应返回 404 NOT_FOUND */
	@Test
	void should_return_404_when_rollback_non_existent_turn() {
		when(applicationService.rollbackToTurn(any(), any(), any()))
			.thenThrow(new BusinessException(AppError.SESSION_NOT_FOUND, TURN_ID));
		webClient.post()
			.uri("/api/session/{id}/turn/{turnId}/rollback?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/** POST rollback service 抛 RuntimeException，应返回 500 INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_rollback_throws_unknown_exception() {
		when(applicationService.rollbackToTurn(any(), any(), any())).thenThrow(new RuntimeException("文件回滚 IO 异常"));
		webClient.post()
			.uri("/api/session/{id}/turn/{turnId}/rollback?workspaceId={ws}", SESSION_ID, TURN_ID, WORKSPACE_ID)
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
