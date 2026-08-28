package com.yuemo.ai.chat.domain.port.repository;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.TodoItem;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

/**
 * Todo 任务清单持久化端口（Repository）。
 * <p>
 * 由基础设施层提供实现（如 {@code YuemoTodoRepository}），application/infrastructure 层通过此端口注入，
 * 实现依赖反转，避免上层直接依赖具体持久化类。
 * </p>
 * <p>
 * 语义：每个 session 维护一份独立的 todo 列表，覆盖式写入（每次 {@link #save} 原子替换整个文件）。 turn 开始时由编排器调用
 * {@link #save} 写入空列表清空上一 turn 的任务， 确保每个 turn 的 todos 只反映当前 turn 的任务清单，不污染下一个 turn。
 * </p>
 */
public interface TodoRepository {

	/**
	 * 加载指定 session 的 todo 列表。
	 * @param workspaceId 工作区 ID（定位项目目录）
	 * @param sessionId 会话 ID（定位 session 级 todos 文件）
	 * @return todo 列表；文件不存在或为空时返回空列表
	 */
	List<TodoItem> load(WorkspaceId workspaceId, SessionId sessionId);

	/**
	 * 保存 todo 列表（覆盖式原子写入）。
	 * <p>
	 * 校验职责由调用方通过 {@code TodoList.validate(List, int)} 完成，本方法仅负责持久化。
	 * </p>
	 * @param workspaceId 工作区 ID（定位项目目录）
	 * @param sessionId 会话 ID（定位 session 级 todos 文件）
	 * @param todos 待保存的 todo 列表（不能为 null）
	 * @throws IllegalArgumentException todos 为 null
	 * @throws IllegalStateException 文件写入失败
	 */
	void save(WorkspaceId workspaceId, SessionId sessionId, List<TodoItem> todos);

	/**
	 * 删除指定 session 的 todo 文件（会话删除时调用，避免孤儿文件残留）。
	 * <p>
	 * 文件不存在时静默返回（幂等）。
	 * </p>
	 * @param workspaceId 工作区 ID（定位项目目录）
	 * @param sessionId 会话 ID（定位 session 级 todos 文件）
	 * @throws IllegalStateException 文件删除失败
	 */
	void delete(WorkspaceId workspaceId, SessionId sessionId);

}
