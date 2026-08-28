package com.yuemo.ai.chat.interfaces.controller.core;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.interfaces.dto.PermissionResolveRequest;
import com.yuemo.ai.chat.interfaces.dto.PermissionResolveResponse;

import jakarta.validation.Valid;

import lombok.extern.slf4j.Slf4j;

/**
 * 权限询问控制器（REST）。
 *
 * <p>
 * 提供 PlanEnterTool/ExitPlanModeTool 及 ParallelToolCallingManager 编排的 Ask 权限决策的阻塞-回复机制的
 * REST 端点。 前端收到 {@code session.next.permission.asked} SSE 事件后展示权限确认对话框，
 * 用户选择后调用本端点提交决策，唤醒阻塞的工具执行线程。
 * </p>
 *
 * <p>
 * 端点列表：
 * </p>
 * <ul>
 * <li>GET /api/session/:id/permission — 列出当前 pending 权限询问（SSE 重连/会话切换后恢复 UI）</li>
 * <li>POST /api/session/:id/permission/:askId/resolve — 回复权限询问</li>
 * </ul>
 *
 * <p>
 * <b>双通道设计</b>（对齐 opencode）：SSE 实时通知（最优延迟） + HTTP 状态查询（正确性兜底）。 live 事件 PermissionAsked
 * durable=false 不持久化，用户刷新页面/切换会话/SSE 断线重连后 通过 GET 端点拉取当前 pending
 * 询问重建对话框，避免后端阻塞等待超时导致工具调用失败。
 * </p>
 */
@RestController
@RequestMapping("/api/session")
@Slf4j
public class PermissionController {

	private final PermissionApplicationService permissionApplicationService;

	public PermissionController(PermissionApplicationService permissionApplicationService) {
		this.permissionApplicationService = permissionApplicationService;
	}

	/**
	 * 列出指定会话当前所有 pending 权限询问。
	 * <p>
	 * 前端在 SSE 订阅成功（onOpen）后调用此端点拉取 pending 列表，重建权限确认对话框 UI 状态。 覆盖场景：刷新页面、切换会话、SSE
	 * 断线重连——live 事件不持久化，靠此 HTTP 端点兜底。
	 * </p>
	 * @param id 会话 id
	 * @return pending 询问列表（按 timestamp 升序），无则返回空列表
	 */
	@GetMapping("/{id}/permission")
	public ResponseEntity<List<PermissionAsked>> listPendingPermissions(@PathVariable String id) {
		List<PermissionAsked> pending = permissionApplicationService.listPendingPermissions(SessionId.of(id));
		return ResponseEntity.ok(pending);
	}

	/**
	 * 回复权限询问。
	 * <p>
	 * 前端收到 {@code session.next.permission.asked} 事件后展示权限确认对话框， 用户选择后调用此端点提交决策。
	 * </p>
	 * @param id 会话 id
	 * @param askId 询问 id（来自 SSE 事件）
	 * @param request 决策请求体
	 * @return 回复结果（resolved=true 表示唤醒阻塞线程成功，false 表示 askId 不存在或已超时）
	 */
	@PostMapping("/{id}/permission/{askId}/resolve")
	public ResponseEntity<PermissionResolveResponse> resolvePermission(@PathVariable String id,
			@PathVariable String askId, @Valid @RequestBody PermissionResolveRequest request) {
		AskId askIdValue = AskId.of(askId);
		log.info("[PERMISSION-RESOLVE] session={} askId={} decision={} remember={}", id, askIdValue, request.decision(),
				request.remember());
		boolean resolved = permissionApplicationService.resolvePermission(askIdValue, request.decision(),
				request.remember());
		return ResponseEntity.ok(new PermissionResolveResponse(askIdValue, resolved));
	}

}
