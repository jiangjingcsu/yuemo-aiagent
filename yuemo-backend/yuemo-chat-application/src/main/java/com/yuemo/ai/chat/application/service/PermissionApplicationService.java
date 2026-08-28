package com.yuemo.ai.chat.application.service;

import java.util.List;

import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.permission.PermissionAskPort;

import org.springframework.stereotype.Component;

/**
 * 权限询问应用服务（薄委派）。
 *
 * <p>
 * 接口层 {@code PermissionController} 通过本服务调用 domain 端口 {@link PermissionAskPort}， 避免接口层直接依赖
 * domain 端口，符合 DDD 严格分层（interface → application → domain）。
 * </p>
 *
 * <p>
 * 业务规则集中在 {@link PermissionAskPort} 实现内（Coordinator 完成 CompletableFuture 唤醒）， 本服务仅做委派。
 * </p>
 */
@Component
public final class PermissionApplicationService {

	private final PermissionAskPort permissionAskPort;

	public PermissionApplicationService(PermissionAskPort permissionAskPort) {
		this.permissionAskPort = permissionAskPort;
	}

	/**
	 * 回复权限询问，唤醒阻塞的工具执行线程。
	 * @param askId 询问 id（来自 SSE 事件）
	 * @param decision 用户决策（ALLOW 或 DENY）
	 * @param remember 是否记住决策
	 * @return true 表示唤醒成功，false 表示 askId 不存在或已超时
	 */
	public boolean resolvePermission(AskId askId, PermissionEffect decision, boolean remember) {
		return permissionAskPort.resolve(askId, decision, remember);
	}

	/**
	 * 列出指定会话当前所有 pending 权限询问（薄委派）。
	 * <p>
	 * 供接口层 {@code PermissionController} GET 端点调用，前端 SSE 重连/会话切换后拉取 pending 列表恢复 UI。
	 * </p>
	 * @param sessionId 会话 id
	 * @return pending 询问列表（按 timestamp 升序），无则返回空列表
	 */
	public List<PermissionAsked> listPendingPermissions(SessionId sessionId) {
		return permissionAskPort.listPending(sessionId);
	}

}
