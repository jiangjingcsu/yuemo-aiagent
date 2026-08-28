package com.yuemo.ai.chat.domain.port.repository;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

/**
 * 会话存储清理端口 —— 递归删除 session 的全部持久化文件。
 * <p>
 * 新目录结构下，一个 session 的所有文件（events/audio/meta/todos/tool-output/snapshots/tts-audio 及
 * subagents/ 子树）收敛在 session 独立目录下，删除时递归删该目录即可，零孤儿风险。 此端口统一替代原先分散在
 * EventStore/SessionRepository/TodoRepository/FileSnapshotPort 四处的清理逻辑， 由 application 层
 * {@code deleteSession} 编排调用。
 * </p>
 */
public interface SessionStorageCleaner {

	/**
	 * 递归删除 session 的整个目录（含子 session 的 subagents/ 子树）。
	 * <p>
	 * 目录不存在时静默忽略；删除成功后由实现层同步清理内部反查缓存。
	 * </p>
	 * @param sessionId 会话 ID
	 */
	void deleteSessionDir(SessionId sessionId);

}