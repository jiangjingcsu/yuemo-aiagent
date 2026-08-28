package com.yuemo.ai.chat.application.service;

import java.util.concurrent.atomic.AtomicBoolean;

import com.yuemo.ai.chat.domain.port.gateway.ChatStreamHandle;

import lombok.Setter;

/**
 * per-session turn 执行技术态。
 * <p>
 * 持有单 turn 串行的 busy CAS 标记 + LLM 调用句柄（interrupt/完成信号挂载），与领域聚合根缓存
 * 物理分离。本类不持有任何领域聚合根/读模型，仅承载执行层技术状态。
 * </p>
 * <p>
 * <b>角色定位</b>（按设计文档 2026-08-07-session-aggregate-refactor）：从原 SessionRuntime 上帝对象拆分
 * 出来的"执行态"半部，对应"单 turn 串行 + LLM 调用取消"两个执行层关注点。聚合根/读模型的生命周期管理
 * 归 turn 级容器与 registry，与本类无依赖关系（双向解耦）。
 * </p>
 * <p>
 * 线程安全：{@code busy} 用 CAS，{@code handle} 用 volatile。所有方法可被 chatStream 虚拟线程与 HTTP 线程并发访问。
 * </p>
 *
 * <p>
 * 生命周期时序：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant HT as HTTP 线程
 *     participant EXEC as SessionExecutionContext
 *     participant B as AtomicBoolean busy
 *     participant VT as chatStream 虚拟线程
 *
 *     Note over EXEC: 初始状态 busy=false<br/>handle=null
 *
 *     HT->>EXEC: tryAcquireBusy()
 *     EXEC->>B: CAS(false→true)
 *     B-->>HT: true（成功占用）
 *
 *     VT->>EXEC: setHandle(ChatStreamHandle)
 *
 *     HT->>EXEC: isBusy()
 *     EXEC-->>HT: busy 状态（供 AggregateCache.finalizeOrphanTurns 决策）
 *
 *     HT->>EXEC: removeHandle()
 *     EXEC-->>HT: 旧 handle（调用方据 cancel）
 *
 *     HT->>EXEC: releaseBusy()
 *     EXEC->>B: set(false)
 *
 *     HT->>EXEC: close()（session 删除时）
 *     EXEC->>EXEC: cancel handle + join completion
 * ```
 * @formatter:on
 */
public final class SessionExecutionContext {

	/**
	 * per-session busy 标记：防止并发 prompt（单 turn 串行）
	 */
	private final AtomicBoolean busy = new AtomicBoolean(false);

	/**
	 * per-session LLM 调用句柄。用于 interrupt 时真正取消正在执行的 LLM
	 * 调用（{@link ChatStreamHandle#cancel()}）， 调用方通过 {@link ChatStreamHandle#completion()}
	 * 挂载 turn 终结逻辑。 volatile 保证单写多读的可见性。
	 */
	@Setter
	private volatile ChatStreamHandle handle;

	// ============ busy ============

	/**
	 * CAS 抢占 busy：成功返回 true，会话已被占用返回 false
	 */
	public boolean tryAcquireBusy() {
		return busy.compareAndSet(false, true);
	}

	/**
	 * 释放 busy：允许接受新 prompt
	 */
	public void releaseBusy() {
		busy.set(false);
	}

	/**
	 * 返回当前 busy 状态。
	 * <p>
	 * 供调用方调 {@code SessionProjector.finalizeOrphanTurns} 时决策是否兜底终结孤立 turn（busy 时跳过）。
	 * 两对象解耦：上层容器不持有 busy，通过本方法读取。
	 * </p>
	 */
	public boolean isBusy() {
		return busy.get();
	}

	// ============ handle ============

	/**
	 * 移除并返回旧调用句柄（interrupt / 启动异常兜底用）
	 */
	public ChatStreamHandle removeHandle() {
		ChatStreamHandle old = handle;
		handle = null;
		return old;
	}

	/**
	 * session 关闭时清理（session 删除时调用）。
	 * <p>
	 * 防御性 cancel handle（如有）+ 等待 completion 回调执行完毕。
	 * </p>
	 * <p>
	 * cancel 后同步等待 completion 结束：completion 回调内部会执行 publishBatch(TurnEnded/TurnFailed) +
	 * saveMeta + releaseBusy，若调用方在 close 返回后立即 eventBus.remove，会与回调的 publishBatch 竞态 导致
	 * "session 未注册 workspace 映射" 异常。join 保证回调先执行完毕。
	 * </p>
	 */
	public void close() {
		ChatStreamHandle old = handle;
		handle = null;
		if (old != null) {
			old.cancel();
			// ponytail: 等待 completion 回调执行完毕。cancel 触发 completion 异常完成，
			// join 会抛 CompletionException，这里吞掉--cancel 场景的异常是预期行为。
			try {
				old.completion().join();
			}
			catch (Exception ignored) {
				// cancel 触发的异常完成，忽略
			}
		}
	}

}
