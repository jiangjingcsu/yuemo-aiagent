package com.yuemo.ai.chat.application.event;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;

import lombok.extern.slf4j.Slf4j;

/**
 * 会话注册表（包内组件）：维护 session 级的两类映射。
 * <ul>
 * <li><b>sessionWorkspaces</b>（sessionId -&gt; workspaceId）：用于发布时填充
 * envelope.workspaceId；主 session 与 subagent 子 session 创建时经 {@link #register} 注册，删除时经
 * {@link #remove} 清理。</li>
 * <li><b>sessionLocks</b>（sessionId -&gt; {@link ReentrantLock}）：保证同一 session 的 publish
 * 串行化，确保事件入 队列顺序 = publish 调用顺序 = SSE 推送顺序；不同 session 可并行。</li>
 * </ul>
 * <p>
 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上，{@code synchronized}
 * 持锁阻塞时会 <b>pin</b> 虚拟线程到载体线程，浪费平台线程；{@link ReentrantLock} 不触发 pinning。
 * </p>
 * <p>
 * ponytail: 锁用 {@link ConcurrentHashMap#computeIfAbsent} 原子获取/创建，保证同一 session
 * 始终拿到同一把锁。天花板—— {@link #remove} 删除锁与新 publish 创建锁存在竞态，但 remove 仅在 session 删除时调用，此时不应有
 * in-flight publish。
 * </p>
 */
@Slf4j
final class SessionRegistry {

	/** sessionId -&gt; workspaceId 映射（发布时填充 envelope.workspaceId）。 */
	private final Map<SessionId, WorkspaceId> sessionWorkspaces = new ConcurrentHashMap<>();

	/** per-session 推送锁映射（串行化同 session 的发布，保证顺序）。 */
	private final Map<SessionId, ReentrantLock> sessionLocks = new ConcurrentHashMap<>();

	/**
	 * 幂等注册 session 所属 workspace 映射（有变化才打日志，避免读接口反复轮询产生噪音日志）。
	 * @param sessionId 会话 ID
	 * @param workspaceId 工作区 ID
	 */
	void register(SessionId sessionId, WorkspaceId workspaceId) {
		WorkspaceId previous = sessionWorkspaces.put(sessionId, workspaceId);
		if (!workspaceId.equals(previous)) {
			log.info("[EventBus] 注册 session 映射 | sessionId={} | workspaceId={}", sessionId, workspaceId);
		}
	}

	/**
	 * 查询 session 所属 workspace（未注册返回 null，由调用方决定是否快速失败）。
	 */
	WorkspaceId workspaceOf(SessionId sessionId) {
		return sessionWorkspaces.get(sessionId);
	}

	/**
	 * 获取或创建 per-session {@link ReentrantLock}（原子，同一 session 恒同锁）。
	 */
	ReentrantLock lock(SessionId sessionId) {
		return sessionLocks.computeIfAbsent(sessionId, k -> new ReentrantLock());
	}

	/**
	 * 移除会话的 workspace 映射与 per-session 锁（会话删除时调用）。
	 */
	void remove(SessionId sessionId) {
		sessionWorkspaces.remove(sessionId);
		sessionLocks.remove(sessionId);
		log.info("[EventBus] 移除会话事件总线映射 | sessionId={}", sessionId);
	}

}