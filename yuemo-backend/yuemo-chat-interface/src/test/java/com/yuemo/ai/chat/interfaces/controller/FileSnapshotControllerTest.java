package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.yuemo.ai.chat.application.service.FileSnapshotApplicationService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort.SnapshotEntry;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import com.yuemo.ai.chat.interfaces.dto.SnapshotResponse;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * FileSnapshotController API 契约测试。
 * <p>
 * 验证 2 个文件快照端点（列表 / 回滚）的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向 GET：2 个用例（非空列表 + 空列表）</li>
 * <li>反向 GET：2 个用例（缺 workspaceId / 缺 filePath 必填参数）</li>
 * <li>正向 POST rollback：1 个用例（204 No Content）</li>
 * <li>反向 POST rollback：3 个用例（BusinessException(SESSION_NOT_FOUND) /
 * IllegalArgumentException / RuntimeException）</li>
 * </ul>
 * <p>
 * ponytail: Controller 方法签名中 @RequestParam 默认 required=true，缺参时 WebFlux 抛
 * ServerWebInputException，GlobalExceptionHandler 翻译为 400 PARAM_MISSING。
 * </p>
 */
@WebFluxTest(controllers = FileSnapshotController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { FileSnapshotController.class, GlobalExceptionHandler.class })
class FileSnapshotControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	FileSnapshotApplicationService service;

	private static final String WS_ID = "550e8400-e29b-41d4-a716-446655440000";

	private static final String SESSION_ID = "ses_000001";

	private static final String FILE_PATH = "/tmp/file1.txt";

	/** GET /api/session/{sessionId}/snapshots 应返回 200 + 快照列表（按时间倒序） */
	@Test
	void should_list_snapshots_with_non_empty() {
		TurnId turnId = TurnId.of("turn_000001");
		SessionId sessionId = SessionId.of(SESSION_ID);
		SnapshotEntry entry1 = new SnapshotEntry(SnapshotId.of("snap_001"), FILE_PATH, 1700000000000L, 1024L, turnId,
				turnId, sessionId, false);
		SnapshotEntry entry2 = new SnapshotEntry(SnapshotId.of("snap_002"), FILE_PATH, 1700000001000L, 2048L, turnId,
				turnId, sessionId, false);
		when(service.listSnapshots(anyString(), any(WorkspaceId.class), any(SessionId.class)))
			.thenReturn(List.of(entry2, entry1));
		webClient.get()
			.uri("/api/session/{sid}/snapshots?workspaceId={ws}&filePath={fp}", SESSION_ID, WS_ID, FILE_PATH)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(SnapshotResponse.class)
			.hasSize(2);
	}

	/** GET /api/session/{sessionId}/snapshots 无快照时应返回 200 + 空列表 */
	@Test
	void should_list_snapshots_with_empty() {
		when(service.listSnapshots(anyString(), any(WorkspaceId.class), any(SessionId.class))).thenReturn(List.of());
		webClient.get()
			.uri("/api/session/{sid}/snapshots?workspaceId={ws}&filePath={fp}", SESSION_ID, WS_ID, FILE_PATH)
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(SnapshotResponse.class)
			.hasSize(0);
	}

	/** GET /api/session/{sessionId}/snapshots 缺 workspaceId 应返回 400 PARAM_MISSING */
	@Test
	void should_return_400_when_list_without_workspace_id() {
		webClient.get()
			.uri("/api/session/{sid}/snapshots?filePath={fp}", SESSION_ID, FILE_PATH)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** GET /api/session/{sessionId}/snapshots 缺 filePath 应返回 400 PARAM_MISSING */
	@Test
	void should_return_400_when_list_without_file_path() {
		webClient.get()
			.uri("/api/session/{sid}/snapshots?workspaceId={ws}", SESSION_ID, WS_ID)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_param_missing");
	}

	/** POST /api/snapshots/{snapshotId}/rollback 应返回 204 No Content */
	@Test
	void should_rollback_with_204() {
		doNothing().when(service).rollback(any(SnapshotId.class), any(WorkspaceId.class));
		webClient.post()
			.uri("/api/snapshots/{snapshotId}/rollback?workspaceId={ws}", "snap_001", WS_ID)
			.exchange()
			.expectStatus()
			.isNoContent();
	}

	/**
	 * POST rollback service 抛 BusinessException(SESSION_NOT_FOUND)（snapshotId 不存在）应返回 404
	 * NOT_FOUND
	 */
	@Test
	void should_return_404_when_rollback_snapshot_not_found() {
		doThrow(new BusinessException(AppError.SESSION_NOT_FOUND, "snap-001")).when(service)
			.rollback(any(SnapshotId.class), any(WorkspaceId.class));
		webClient.post()
			.uri("/api/snapshots/{snapshotId}/rollback?workspaceId={ws}", "snap_001", WS_ID)
			.exchange()
			.expectStatus()
			.isNotFound()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_session_not_found");
	}

	/**
	 * POST rollback service 抛 IllegalArgumentException（workspaceId 不存在）应返回 400
	 * BAD_REQUEST
	 */
	@Test
	void should_return_400_when_rollback_workspace_not_found() {
		doThrow(new IllegalArgumentException("工作区不存在: " + WS_ID)).when(service)
			.rollback(any(SnapshotId.class), any(WorkspaceId.class));
		webClient.post()
			.uri("/api/snapshots/{snapshotId}/rollback?workspaceId={ws}", "snap_001", WS_ID)
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request");
	}

	/** POST rollback service 抛 RuntimeException 应返回 500 INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_rollback_throws_unknown_exception() {
		doThrow(new RuntimeException("磁盘 IO 异常")).when(service).rollback(any(SnapshotId.class), any(WorkspaceId.class));
		webClient.post()
			.uri("/api/snapshots/{snapshotId}/rollback?workspaceId={ws}", "snap_001", WS_ID)
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
