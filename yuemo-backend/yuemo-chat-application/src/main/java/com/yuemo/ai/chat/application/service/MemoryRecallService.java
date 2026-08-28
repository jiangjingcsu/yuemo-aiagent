package com.yuemo.ai.chat.application.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryQuery;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.port.memory.MemoryRecaller;
import com.yuemo.ai.chat.domain.port.memory.MemoryRepository;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

/**
 * MemoryRecaller 实现 — 基于 {@link MemoryRepository} 端口的召回用例编排。
 * <p>
 * 职责收敛为「召回用例 + 访问计数副作用」，不直接触碰 VectorStore（读经 {@code repository.search}， 写经
 * {@code repository.mutate}），依赖倒置到端口、可替换底层实现。
 * </p>
 * <p>
 * <b>仓储绑定</b>：本类由 Spring 管理生命周期（定时调度器、虚拟线程池），持有的 {@link MemoryRepository} 不固定 —— 经
 * {@link #bind} 由 {@code MemoryBindingService} 在解析配置后回调绑定当前生效的仓储（回调绑定，不使用 Spring
 * 自动注册）。配置变更重新绑定后， 后续召回自动走新仓储。
 * </p>
 * <p>
 * 召回副作用（访问计数刷新）对齐设计文档 §7.1「异步批量刷新」：
 * <ul>
 * <li>召回命中后仅记录待刷新的记忆 id，不立即写库</li>
 * <li>累计达到 {@link #FLUSH_THRESHOLD}（10 条）或空闲 {@link #IDLE_FLUSH_MS}（30 秒）批量 flush</li>
 * </ul>
 * <p>
 * 刷新走 {@link MemoryRepository#mutate} 原子读-改-写：锁内基于最新状态刷新访问计数，
 * 既不持有召回时的旧快照（避免覆盖删除/修改），也不会复活已删除/已归档记忆（对齐设计文档 §6.2）。
 * </p>
 */
@Slf4j
@Component
public class MemoryRecallService implements MemoryRecaller {

	private static final int FLUSH_THRESHOLD = 10;

	private static final long IDLE_FLUSH_MS = 30_000L;

	/**
	 * 记忆仓储端口 —— 召回读（search）+ 访问计数刷新写（mutate）都经此端口，依赖倒置不绑定具体实现； volatile 引用由
	 * {@link MemoryBindingService#rebind()} 回调绑定/替换
	 */
	private volatile MemoryRepository repository;

	/**
	 * 待刷新访问计数的记忆 id 集（刷新时锁内重读最新状态，不持有 Memory 快照）
	 */
	private final Set<String> pendingIds = ConcurrentHashMap.newKeySet();

	private final ReentrantLock flushLock = new ReentrantLock();

	/**
	 * 定时触发器 —— 单平台线程调度器，仅负责按空闲间隔「报时」；刷新处理全部交给虚拟线程池，平台线程不承载业务逻辑
	 */
	private final ScheduledExecutorService scheduler;

	/**
	 * 访问计数刷新虚拟线程池 —— 每个刷新任务一个虚拟线程执行（等价于 newVirtualThreadPerTaskExecutor，命名便于日志观测）
	 */
	private final ExecutorService flushExecutor = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("memory-flush-", 0).factory());

	public MemoryRecallService() {
		// 平台单线程执行器仅仅起到一个报时的作用；仓储经 bind() 由绑定器注入
		this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "memory-access-flush");
			t.setDaemon(true);
			return t;
		});
		this.scheduler.scheduleWithFixedDelay(this::flushPending, IDLE_FLUSH_MS, IDLE_FLUSH_MS, TimeUnit.MILLISECONDS);
	}

	/**
	 * 绑定当前生效的记忆仓储（由 {@code MemoryBindingService} 在解析配置后回调；配置变更重新绑定）。
	 * @param repository 当前生效的 MemoryRepository 实现（非 null）
	 */
	public void bind(MemoryRepository repository) {
		this.repository = repository;
	}

	@Override
	public MemoryRecallResult recall(MemoryQuery query) {
		List<Memory> memories = repository.search(query);

		// 异步累计访问计数，批量刷新（对齐设计文档 §7.1）
		for (var memory : memories) {
			pendingIds.add(memory.id().value());
		}
		if (pendingIds.size() >= FLUSH_THRESHOLD) {
			flushPending();
		}

		String formattedText = MemoryRecallResult.formatMemories(memories);
		return new MemoryRecallResult(memories, formattedText);
	}

	/**
	 * 批量刷新访问计数：提交到虚拟线程池异步执行，不阻塞召回主流程
	 */
	private void flushPending() {
		try {
			flushExecutor.submit(this::doFlush);
		}
		catch (RejectedExecutionException e) {
			// 池已关闭（shutdown 竞态），本次刷新任务丢弃，忽略即可
			log.debug("[MEMORY] 访问计数刷新任务被拒（池已关闭）: error={}", e.getMessage());
		}
	}

	/**
	 * 刷新执行体（运行于虚拟线程池）—— 快照待刷 id 后逐条 mutate 原子读-改-写，基于锁内最新状态
	 */
	private void doFlush() {
		if (pendingIds.isEmpty()) {
			return;
		}
		List<String> snapshot;
		flushLock.lock();
		try {
			snapshot = new ArrayList<>(pendingIds);
			pendingIds.clear();
		}
		finally {
			flushLock.unlock();
		}
		for (String id : snapshot) {
			try {
				// 锁内基于最新状态刷新：仅 ACTIVE 记忆才累计访问计数并写回最新内容，
				// 已删除/已归档跳过（防止旧快照覆盖造成「复活」，对齐设计文档 §6.2）
				repository.mutate(MemoryId.of(id), latest -> {
					if (!latest.isRecallable()) {
						return null;
					}
					latest.recordAccess();
					return latest;
				});
			}
			catch (Exception e) {
				log.warn("[MEMORY] 访问计数批量刷新失败: id={}, error={}", id, e.getMessage());
			}
		}
	}

	@PreDestroy
	public void shutdown() {
		// 先停定时触发，再提交兜底刷新并关闭虚拟线程池等待完成（会话关闭强制刷新语义）
		scheduler.shutdown();
		flushPending();
		flushExecutor.shutdown();
		try {
			if (!flushExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
				flushExecutor.shutdownNow();
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			flushExecutor.shutdownNow();
		}
	}

}
