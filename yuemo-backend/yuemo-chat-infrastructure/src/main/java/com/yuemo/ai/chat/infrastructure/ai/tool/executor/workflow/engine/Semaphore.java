package com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.engine;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 支持取消的并发信号量（引擎内部，agent() 并发槽）。
 * <p>
 * 使用 {@link ReentrantLock}（项目硬规定：虚拟线程池上禁止 synchronized，并发互斥必须用 ReentrantLock）。acquire
 * 在等待时轮询取消令牌（{@link CompletableFuture#isDone()}）， 已取消则不占槽、快速失败。
 * </p>
 */
public final class Semaphore {

	private final int permits;

	private int available;

	private final ReentrantLock lock = new ReentrantLock();

	public Semaphore(int permits) {
		this.permits = Math.max(1, permits);
		this.available = this.permits;
	}

	/**
	 * 获取一个许可。等待期间轮询取消：取消后不占槽并抛 {@link WorkflowAbortedException}。
	 * @param cancellation 取消令牌（isDone = 已取消；可 null = 不可取消）
	 * @return 释放器（调用方 finally 中释放）
	 */
	public AutoCloseable acquire(CompletableFuture<Void> cancellation) {
		if (cancellation != null && cancellation.isDone()) {
			throw new WorkflowAbortedException();
		}
		while (true) {
			lock.lock();
			try {
				if (available > 0) {
					available--;
					return this::release;
				}
			}
			finally {
				lock.unlock();
			}
			if (cancellation != null && cancellation.isDone()) {
				throw new WorkflowAbortedException();
			}
			try {
				Thread.sleep(10);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new WorkflowAbortedException();
			}
		}
	}

	/** 释放一个许可（唤醒下一个等待者由轮询自然完成）。 */
	public void release() {
		lock.lock();
		try {
			available = Math.min(permits, available + 1);
		}
		finally {
			lock.unlock();
		}
	}

}