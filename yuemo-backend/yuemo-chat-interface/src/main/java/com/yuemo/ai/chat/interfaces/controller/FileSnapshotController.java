package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.FileSnapshotApplicationService;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.dto.SnapshotResponse;

import lombok.extern.slf4j.Slf4j;

/**
 * 文件快照控制器（REST）。
 *
 * <p>
 * 提供文件快照的查询和回滚端点。 Edit/Write 工具在修改文件前自动创建快照， 用户可通过本控制器列出快照并回滚到指定版本。
 * </p>
 *
 * <p>
 * 端点列表：
 * </p>
 * <ul>
 * <li>GET
 * /api/session/{sessionId}/snapshots?workspaceId={workspaceId}&filePath={filePath} — 列出某
 * session 内某文件的快照</li>
 * <li>POST /api/snapshots/{snapshotId}/rollback?workspaceId={workspaceId} —
 * 回滚到指定快照（快照是全局资源，不需 sessionId）</li>
 * </ul>
 *
 * <p>
 * URL 风格说明：listSnapshots 按 session 隔离查询，嵌套在 session 路径下符合 RESTful 资源层级语义； rollback 操作的
 * snapshotId 是全局唯一资源，扁平路径更简洁，无需携带 sessionId 装饰。
 * </p>
 */
@RestController
@Slf4j
public class FileSnapshotController {

	private final FileSnapshotApplicationService snapshotService;

	public FileSnapshotController(FileSnapshotApplicationService snapshotService) {
		this.snapshotService = snapshotService;
	}

	/**
	 * 列出某文件在指定 session 内的所有快照。
	 * @param sessionId 会话 ID（按 session 隔离查询）
	 * @param workspaceId 工作区 ID
	 * @param filePath 原始文件路径（绝对路径）
	 * @return 快照列表（按时间倒序）
	 */
	@GetMapping("/api/session/{sessionId}/snapshots")
	public List<SnapshotResponse> listSnapshots(@PathVariable String sessionId, @RequestParam String workspaceId,
			@RequestParam String filePath) {
		log.info("[SNAPSHOT-LIST] sessionId={} workspaceId={} filePath={}", sessionId, workspaceId, filePath);
		return SnapshotResponse
			.fromList(snapshotService.listSnapshots(filePath, WorkspaceId.of(workspaceId), SessionId.of(sessionId)));
	}

	/**
	 * 回滚到指定快照（将快照内容写回原文件）。
	 * @param snapshotId 快照 ID
	 * @param workspaceId 工作区 ID
	 * @return 204 No Content（回滚成功）
	 */
	@PostMapping("/api/snapshots/{snapshotId}/rollback")
	public ResponseEntity<Void> rollback(@PathVariable String snapshotId, @RequestParam String workspaceId) {
		SnapshotId snapshotIdValue = SnapshotId.of(snapshotId);
		log.info("[SNAPSHOT-ROLLBACK] snapshotId={} workspaceId={}", snapshotIdValue, workspaceId);
		snapshotService.rollback(snapshotIdValue, WorkspaceId.of(workspaceId));
		return ResponseEntity.noContent().build();
	}

}
