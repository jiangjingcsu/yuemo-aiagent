package com.yuemo.ai.chat.application.service;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort.SnapshotEntry;

import org.springframework.stereotype.Component;

/**
 * 文件快照应用服务（薄委派）。
 *
 * <p>
 * 接口层 {@code FileSnapshotController} 通过本服务调用 domain 端口 {@link FileSnapshotPort}，
 * 避免接口层直接依赖 domain 端口，符合 DDD 严格分层（interface → application → domain）。
 * </p>
 *
 * <p>
 * port 签名只接收 {@link WorkspaceId}（不传 Workspace 聚合根），由 infra 层实现内部反查 cwd 定位快照目录。 因此本服务无需注入
 * {@code WorkspaceRepository}，仅做字符串到 WorkspaceId 的转换 + 委派。
 * </p>
 *
 * <p>
 * listSnapshots 按 session 隔离：前端文件历史面板展示当前会话内对某文件的所有快照， 不同 session 的快照互不干扰（主 session 与
 * subagent 子 session 的快照分离展示）。
 * </p>
 */
@Component
public final class FileSnapshotApplicationService {

	private final FileSnapshotPort snapshotPort;

	public FileSnapshotApplicationService(FileSnapshotPort snapshotPort) {
		this.snapshotPort = snapshotPort;
	}

	/**
	 * 列出某文件在指定 session 内的所有快照。
	 * @param filePath 原始文件路径（绝对路径）
	 * @param workspaceId 工作区 ID
	 * @param sessionId session ID（按 session 隔离查询）
	 * @return 快照列表（按时间倒序）
	 */
	public List<SnapshotEntry> listSnapshots(String filePath, WorkspaceId workspaceId, SessionId sessionId) {
		return snapshotPort.listSnapshots(filePath, workspaceId, sessionId);
	}

	/**
	 * 回滚到指定快照（将快照内容写回原文件）。
	 * @param snapshotId 快照 ID
	 * @param workspaceId 工作区 ID
	 * @throws IllegalArgumentException 快照 ID 不存在
	 * @throws IllegalStateException 回滚 IO 失败
	 */
	public void rollback(SnapshotId snapshotId, WorkspaceId workspaceId) {
		snapshotPort.rollback(snapshotId, workspaceId);
	}

}
