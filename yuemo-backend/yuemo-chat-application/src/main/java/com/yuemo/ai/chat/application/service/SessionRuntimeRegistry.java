package com.yuemo.ai.chat.application.service;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import com.yuemo.ai.chat.domain.model.session.identity.SessionId;

import org.springframework.stereotype.Component;

/**
 * per-session 运行时注册中心。
 * <p>
 * 管理 per-session 的<b>常驻执行态</b>（{@link SessionExecutionContext}）+ <b>meta 持久化协调锁</b>
 * （{@code metaLock}）+ <b>按 turn 生命周期管理的容器</b>（{@link TurnScopedCache}）。
 * </p>
 * <p>
 * 生命周期对比：
 * </p>
 * <ul>
 * <li>execution：session 创建后常驻，直到 {@code deleteSession} 才随 {@link #remove} 清理</li>
 * <li>metaLock：常驻，保护 Session meta.json 读改写 + saveMeta 串行化（turn 间 rebuild 与 turn 结束持久化
 * usage 并发互斥）</li>
 * <li>turnScopedCache：turn 开始装载（{@link #beginTurnCache}），turn
 * 结束清理（{@link #endTurnCache}）</li>
 * </ul>
 * <p>
 * <b>容器归属</b>：Session 也随 turn 进容器（turn 结束消亡）。turn 间（无容器）的 switchModel/rebuild 必须从
 * meta.json {@code loadMeta} 重新加载最新 Session，改完 saveMeta，由常驻 {@code metaLock} 保证串行化； 下个
 * turn 的 {@code beginTurnCache} 从 meta 加载新配置生效。
 * </p>
 * <p>
 * <b>线程安全</b>：{@link #beginTurnCache} / {@link #endTurnCache} 持 {@code lock} 串行化容器装载/卸载，
 * {@link #metaLockRun} 持 {@code metaLock} 串行化 meta 读改写。选 {@link ReentrantLock} 而非
 * {@code synchronized}——本服务运行在虚拟线程池上，{@code synchronized} 持锁阻塞时会 <b>pin</b> 虚拟线程到
 * 载体线程，浪费平台线程；{@link ReentrantLock} 不触发 pinning。
 * </p>
 * <p>
 * ponytail: 内存注册中心，重启丢失。
 * </p>
 */
@Component
public final class SessionRuntimeRegistry {

	/**
	 * per-session 运行时条目：常驻执行态 + meta 协调锁 + turn 级容器。
	 * <p>
	 * execution 与 metaLock 跨 turn 常驻；turnScopedCache 按 turn 生命周期管理。
	 * </p>
	 */
	public static final class SessionRuntimeEntry {

		private final SessionExecutionContext execution = new SessionExecutionContext();

		/** meta.json 读改写 + saveMeta 串行锁（常驻，跨 turn） */
		private final ReentrantLock metaLock = new ReentrantLock();

		/** 容器装载/卸载串行锁（保护 turnScopedCache 引用切换） */
		private final ReentrantLock lock = new ReentrantLock();

		/** turn 级容器，turn 开始装载、turn 结束清理 */
		private volatile TurnScopedCache turnScopedCache;

		private SessionRuntimeEntry() {
		}

		public SessionExecutionContext execution() {
			return execution;
		}

		public ReentrantLock metaLock() {
			return metaLock;
		}

		/**
		 * 在 metaLock 内执行带返回值的 action（meta.json 读改写 + saveMeta 复合段）。
		 * <p>
		 * 用于 turn 间 switchModel/rebuild 等需 loadMeta+改+saveMeta 原子化的场景， 防止与 turn 结束持久化
		 * usage 快照互相覆盖（lost update）。
		 * </p>
		 * @param action meta 读改写复合段（可返回 Session 等结果）
		 * @param <T> 返回值类型
		 * @return action 的返回值
		 */
		public <T> T metaLockRun(Supplier<T> action) {
			metaLock.lock();
			try {
				return action.get();
			}
			finally {
				metaLock.unlock();
			}
		}

		/**
		 * 在 metaLock 内执行无返回值 action（{@link #metaLockRun(Supplier)} 的 Runnable 重载）。
		 * @param action meta 读改写复合段
		 */
		public void metaLockRun(Runnable action) {
			metaLock.lock();
			try {
				action.run();
			}
			finally {
				metaLock.unlock();
			}
		}

		public TurnScopedCache turnScopedCache() {
			return turnScopedCache;
		}

		public void turnScopedCache(TurnScopedCache cache) {
			this.turnScopedCache = cache;
		}

		/**
		 * 装载 turn 级容器（turn 开始时调用）。
		 * <p>
		 * 持 {@code lock} 串行化装载，避免与 {@link #endTurnCache} 并发切换引用。busy 由调用方
		 * {@code tryAcquireBusy} 管理，本方法不触碰 busy（避免与 admitPrompt 重复占用）。
		 * </p>
		 * @param cache 已组装的 turn 级容器
		 */
		public void beginTurnCache(TurnScopedCache cache) {
			lock.lock();
			try {
				this.turnScopedCache = cache;
			}
			finally {
				lock.unlock();
			}
		}

		/**
		 * 清理 turn 级容器（turn 结束时调用），返回被清理的容器。
		 * <p>
		 * 持 {@code lock} 串行化卸载，返回旧容器供调用方读取 turn 内状态（如持久化 usage 快照）。busy 由调用方
		 * {@code releaseBusy} 管理，本方法不触碰 busy。
		 * </p>
		 * @return 被清理的旧容器（可能为 null，如未装载）
		 */
		public TurnScopedCache endTurnCache() {
			lock.lock();
			try {
				TurnScopedCache old = this.turnScopedCache;
				this.turnScopedCache = null;
				return old;
			}
			finally {
				lock.unlock();
			}
		}

	}

	private final ConcurrentMap<SessionId, SessionRuntimeEntry> runtimes = new ConcurrentHashMap<>();

	public SessionRuntimeRegistry() {
	}

	/** 获取或创建 per-session 运行时条目（首次访问时惰性创建） */
	public SessionRuntimeEntry getOrCreateEntry(SessionId sessionId) {
		return runtimes.computeIfAbsent(sessionId, k -> new SessionRuntimeEntry());
	}

	/** 查询 per-session 运行时条目（不创建）。用于 interrupt 等场景。 */
	public SessionRuntimeEntry getEntry(SessionId sessionId) {
		return runtimes.get(sessionId);
	}

	/** 查询 per-session turn 级容器（无容器时返回空）。 */
	public Optional<TurnScopedCache> getTurnScopedCache(SessionId sessionId) {
		SessionRuntimeEntry entry = runtimes.get(sessionId);
		return entry != null ? Optional.ofNullable(entry.turnScopedCache()) : Optional.empty();
	}

	/** 整体移除 per-session 运行时条目（会话销毁时清理，避免内存泄漏） */
	public void remove(SessionId sessionId) {
		runtimes.remove(sessionId);
	}

}