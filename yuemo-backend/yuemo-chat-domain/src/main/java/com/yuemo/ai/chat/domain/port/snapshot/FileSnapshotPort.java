package com.yuemo.ai.chat.domain.port.snapshot;

import java.util.List;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.SnapshotId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 文件快照端口（被驱动端口）。
 * <p>
 * 定义文件快照的创建、查询、回滚操作。 由 infrastructure 层实现，供 application 层和 Edit/Write 工具调用。
 * </p>
 *
 * <p>
 * 快照用途：Edit/Write 工具在修改文件前备份原内容，支持时光倒流回滚。 快照关联 rootTurnId（根 turn ID），支持按 rootTurn
 * 批量回滚（用于"回退到本轮对话前"场景， 能级联回滚 Subagent 修改的文件）。
 * </p>
 * <p>
 * 快照按 workspaceId 隔离，每个 workspace 维护独立的快照存储区。 IO 异常由实现层翻译为 domain 异常
 * （IllegalStateException），不泄露 java.io.IOException 到 domain。
 * </p>
 */
public interface FileSnapshotPort {

	/**
	 * 创建文件快照（备份原内容），关联当前 turnId 和 rootTurnId。
	 * <p>
	 * 新建文件场景（原文件不存在）：创建 deleted=true 标记快照，回滚时删除文件还原"turn 开始前不存在"状态。
	 * </p>
	 * @param originalFilePath 原始文件路径（绝对路径）
	 * @param workspaceId 工作区 ID
	 * @param turnId 当前 turn ID（子 session 自己的 turnId，用于子 session 独立回退）
	 * @param rootTurnId 根 turn ID（主 session 的 turnId，用于父回退时级联回滚；与 turnId 相同表示主 session
	 * 自己）
	 * @param sessionId 创建快照的 session ID（用于跨 session 隔离 listSnapshots）
	 * @return 快照 ID（始终非 null，新建文件场景返回 deleted=true 的快照 ID）
	 * @throws IllegalStateException 读取原文件或写入快照失败
	 * @throws IllegalStateException turnId 或 rootTurnId 为 null（fast-fail，内部业务流程禁止 null
	 * 兜底）
	 */
	SnapshotId createSnapshot(String originalFilePath, WorkspaceId workspaceId, TurnId turnId, TurnId rootTurnId,
			SessionId sessionId);

	/**
	 * 列出某文件的所有快照（按 session 隔离）。
	 * @param originalFilePath 原始文件路径（绝对路径）
	 * @param workspaceId 工作区 ID
	 * @param sessionId session ID（前端文件历史面板按 session 隔离）
	 * @return 快照信息列表（按时间倒序）
	 */
	List<SnapshotEntry> listSnapshots(String originalFilePath, WorkspaceId workspaceId, SessionId sessionId);

	/**
	 * 列出指定 rootTurnId 创建的所有快照（按时间升序，便于首次获胜回滚）。
	 * <p>
	 * 用于"回退到本轮对话前"场景：批量回滚该 rootTurnId 内所有工具修改的文件， 能级联到 Subagent 的快照（Subagent 的快照
	 * rootTurnId 绑定到主 session 的 turnId）。
	 * </p>
	 * @param rootTurnId 根 turn ID
	 * @param workspaceId 工作区 ID
	 * @return 快照信息列表（按 timestamp 升序，最早的在前——rollbackByRootTurn 依赖此顺序保证首次获胜）
	 */
	List<SnapshotEntry> listSnapshotsByRootTurn(TurnId rootTurnId, WorkspaceId workspaceId);

	/**
	 * 回滚到指定快照（将快照内容写回原文件，或删除文件还原 deleted 标记）。
	 * @param snapshotId 快照 ID
	 * @param workspaceId 工作区 ID
	 * @throws IllegalArgumentException 快照 ID 不存在
	 * @throws IllegalStateException 回滚 IO 失败
	 */
	void rollback(SnapshotId snapshotId, WorkspaceId workspaceId);

	/**
	 * 按 rootTurnId 批量回滚文件快照 + 清理 snapshot 文件（用于"回退到本轮对话前"）。
	 * <p>
	 * 借鉴 opencode plan 函数首次获胜逻辑：按 timestamp 升序遍历该 rootTurnId 的所有快照， 同一文件首次遇到的快照（最早的版本，即
	 * turn 开始前的状态）被执行回滚，后续同文件的快照跳过。 所有 rollback 成功后统一删除 snapshot 文件。
	 * </p>
	 * <p>
	 * 幂等性：同一快照多次回滚结果一致（rollback 是幂等的）。失败时抛异常，snapshot 文件未删除，用户可重试。
	 * </p>
	 * @param rootTurnId 根 turn ID
	 * @param workspaceId 工作区 ID
	 * @return 已回滚的文件数量（0 表示该 rootTurn 无文件修改）
	 * @throws IllegalStateException 回滚 IO 失败（中断循环，已回滚的文件状态保留，用户可重试）
	 */
	int rollbackByRootTurn(TurnId rootTurnId, WorkspaceId workspaceId);

	/**
	 * 删除指定 session 创建的所有快照文件（会话删除时调用，避免孤儿快照残留）。
	 * <p>
	 * 快照文件名以 UUID 命名，与 session 的关联通过快照 JSON 内容中的 {@code sessionId} 字段， 故需扫描快照目录逐个匹配。
	 * ponytail: 全目录扫描，天花板是快照数量极大时单次删除耗时——会话删除是低频操作，可接受。
	 * </p>
	 * @param workspaceId 工作区 ID（定位快照目录）
	 * @param sessionId 创建快照的 session ID
	 */
	void deleteBySession(WorkspaceId workspaceId, SessionId sessionId);

	/**
	 * 快照信息（列表返回用，不含文件内容）。
	 *
	 * @param id 快照 ID
	 * @param originalPath 原始文件路径
	 * @param timestamp 快照时间戳（毫秒）
	 * @param size 原文件大小（字节，deleted=true 时为 0）
	 * @param turnId 关联的 turn ID（子 session 自己的 turnId）
	 * @param rootTurnId 根 turn ID（主 session 的 turnId，用于父回退时级联回滚）
	 * @param sessionId 创建快照的 session ID
	 * @param deleted 原文件是否不存在（true 表示原文件不存在，新建文件场景）
	 */
	record SnapshotEntry(SnapshotId id, String originalPath, long timestamp, long size, TurnId turnId,
			TurnId rootTurnId, SessionId sessionId, boolean deleted) {
	}

}
