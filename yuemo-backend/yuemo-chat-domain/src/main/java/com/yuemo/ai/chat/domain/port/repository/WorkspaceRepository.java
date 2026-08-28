package com.yuemo.ai.chat.domain.port.repository;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * 工作区仓储端口。
 * <p>
 * 由 infrastructure 层实现，负责 Workspace 聚合根的持久化。 一个 Workspace 可包含多个 Session，支持多 Workspace 切换。
 * </p>
 */
public interface WorkspaceRepository {

	/** 保存工作区（新建或更新） */
	WorkspaceId save(Workspace workspace);

	/**
	 * 按 cwd 原子查找或创建：cwd 已存在则复用既有工作区（丢弃候选），否则保存候选。
	 * <p>
	 * 由实现方在锁内完成 check-and-save，保证并发下同一 cwd 只会注册一个工作区（消除「先查再存」的并发窗口）。
	 * </p>
	 * @param cwd 主工作目录（用于查重匹配，按绝对路径规范化比较）
	 * @param candidate 待创建的工作区候选（仅当 cwd 不存在时落盘）
	 * @return 生效的工作区与是否本次新建
	 */
	WorkspaceUpsert findOrCreateByCwd(Path cwd, Workspace candidate);

	/** find-or-create 的返回值：生效工作区 + 是否本次新建。 */
	record WorkspaceUpsert(Workspace workspace, boolean created) {
	}

	/** 按 ID 查找工作区 */
	Optional<Workspace> findById(WorkspaceId id);

	/**
	 * 按 cwd 反查工作区。
	 * <p>
	 * 供 application 层在仅有路径信息（如 HTTP ?cwd= 参数）的场景下解析对应 Workspace 聚合根， 由 application
	 * 层决定找不到时的处理策略（ 如抛 IllegalArgumentException）。 实现内部按 cwd 的绝对路径规范化字符串匹配。
	 * </p>
	 * @param cwd 工作目录；为 null 时返回 Optional.empty()
	 * @return 匹配的 Workspace；不存在时返回 Optional.empty()
	 */
	Optional<Workspace> findByCwd(Path cwd);

	/** 获取所有工作区 */
	List<Workspace> findAll();

	/** 删除工作区 */
	void deleteById(WorkspaceId id);

}
