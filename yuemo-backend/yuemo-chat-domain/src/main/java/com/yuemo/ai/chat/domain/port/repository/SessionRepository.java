package com.yuemo.ai.chat.domain.port.repository;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.usage.UsageSnapshot;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 会话仓储端口 -- 会话元信息 + usage 快照持久化。
 * <p>
 * 仅管理 Session 聚合根的元数据和 usage 快照。事件流持久化由
 * {@link com.yuemo.ai.chat.domain.port.store.EventStore} 负责。
 * </p>
 * <p>
 * 主 session 与子 session（subagent）统一接口：子 session 是独立的 sessionId， 通过 parentSessionId
 * 建立父子关系，由 {@link #findByParent} 查询子 session 列表。
 * </p>
 * <p>
 * 路径定位由实现内部解决（如文件式存储实现通过 SessionPathCache 反查 workspaceId/parentSessionId）， port 签名不携带
 * WorkspaceId（除 {@link #findAllByWorkspace} 需要按 workspace 列出主 session）， 保持 domain 层纯净。
 * </p>
 */
public interface SessionRepository {

	/**
	 * 保存会话元信息（覆盖式写入）。保留 meta 上既有的 usage 快照（语义是「本次变更不涉及 usage」，而非清空）。
	 * <p>
	 * 用于子 session 或不涉及 usage 变更的场景（如 switchModel）。主 session turn 结束时应调用
	 * {@link #saveMeta(Session, UsageSnapshot)} 持久化最新 usage 快照。
	 * </p>
	 * @param session 会话聚合根（从中提取元信息 + workspaceId + parentSessionId 用于路径定位）
	 */
	void saveMeta(Session session);

	/**
	 * 保存会话元信息 + usage 快照（覆盖式写入）。
	 * <p>
	 * 主 session turn 结束时调用，把 session 元信息 + SessionUsage 快照一起持久化。注意 usage 为 null 时会清空
	 * usage 节点（与 {@link #saveMeta(Session)} 的「保留既有快照」语义不同），当前无调用方传 null。
	 * </p>
	 * <p>
	 * 调用方约定：必须在 {@code SessionRuntime.withMetaLock} 内执行，防止与 HTTP 线程的 switchModel
	 * 互相覆盖（lost update）。
	 * </p>
	 * @param session 会话聚合根
	 * @param usage SessionUsage 快照
	 */
	void saveMeta(Session session, UsageSnapshot usage);

	/**
	 * 加载会话元信息（重构 Session 聚合根，不加载事件流）。
	 * @param sessionId 会话 ID
	 * @return Session 聚合根；不存在时返回 empty
	 */
	Optional<Session> loadMeta(SessionId sessionId);

	/**
	 * 读取持久化的 usage 快照。
	 * @param sessionId 会话 ID
	 * @return usage 快照；不存在或无 usage 节点时返回 empty
	 */
	Optional<UsageSnapshot> loadUsageSnapshot(SessionId sessionId);

	/**
	 * 列出指定 workspace 下所有主 session（仅元信息，按更新时间倒序）。
	 * <p>
	 * 不包含子 session（parentSessionId 不为 null 的 session）。
	 * </p>
	 * @param workspaceId 工作区 ID
	 * @return 主 session 列表（按更新时间倒序）
	 */
	List<Session> findAllByWorkspace(WorkspaceId workspaceId);

	/**
	 * 统计指定 workspace 下主 session 数量（不含子 session）。
	 * @param workspaceId 工作区 ID
	 * @return 主 session 数量
	 */
	long countByWorkspace(WorkspaceId workspaceId);

	/**
	 * 列出指定父 session 下的所有子 session（subagent）。
	 * @param parentSessionId 父会话 ID
	 * @return 子 session 列表（仅元信息），无子 session 时返回空列表
	 */
	List<Session> findByParent(SessionId parentSessionId);

	/**
	 * 仅删除元信息 + usage 快照 + 衍生物目录 + 缓存项。
	 * <p>
	 * 事件流由 {@link com.yuemo.ai.chat.domain.port.store.EventStore#deleteBySession} 负责，由
	 * application 层编排调用。
	 * </p>
	 * @param sessionId 会话 ID
	 */
	void deleteMetaById(SessionId sessionId);

}
