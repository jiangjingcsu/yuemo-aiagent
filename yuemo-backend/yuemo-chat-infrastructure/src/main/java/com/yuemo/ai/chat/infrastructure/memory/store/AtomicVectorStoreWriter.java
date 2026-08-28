package com.yuemo.ai.chat.infrastructure.memory.store;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * 原子向量存储写入器 — 批量 flush + 原子替换 + 滚动备份。
 * <p>
 * 写入策略：
 * <ul>
 * <li>累计脏计数，达到 {@link #FLUSH_THRESHOLD} 时触发异步 flush</li>
 * <li>空闲 {@link #IDLE_FLUSH_MS} 后定时空闲 flush</li>
 * <li>应用关闭时 force flush 保证数据不丢</li>
 * </ul>
 * <p>
 * 文件策略：
 * <ul>
 * <li>先写 .tmp 临时文件，成功后原子 rename 覆盖</li>
 * <li>覆盖前滚动备份到 .bak1 / .bak2 / .bak3</li>
 * <li>最多保留 {@link #MAX_BACKUPS} 份备份</li>
 * </ul>
 */
@Slf4j
@Component
public class AtomicVectorStoreWriter {

	private static final int FLUSH_THRESHOLD = 10;

	private static final long IDLE_FLUSH_MS = 30_000L;

	private static final int MAX_BACKUPS = 3;

	private final MemoryStoreRegistry storeRegistry;

	private final AtomicInteger dirtyCount = new AtomicInteger(0);

	private final ReentrantLock flushLock = new ReentrantLock();

	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread t = new Thread(r, "memory-vector-flush");
		t.setDaemon(true);
		return t;
	});

	public AtomicVectorStoreWriter(MemoryStoreRegistry storeRegistry) {
		this.storeRegistry = storeRegistry;
	}

	/** 请求 flush（写入后调用） */
	public void requestFlush() {
		int count = dirtyCount.incrementAndGet();
		if (count >= FLUSH_THRESHOLD) {
			dirtyCount.set(0);
			scheduler.submit(this::doFlush);
		}
	}

	/** 强制 flush（同步） */
	public void forceFlush() {
		dirtyCount.set(0);
		doFlush();
	}

	/** 定时空闲 flush */
	@Scheduled(fixedRate = IDLE_FLUSH_MS)
	public void idleFlush() {
		if (dirtyCount.getAndSet(0) > 0) {
			scheduler.submit(this::doFlush);
		}
	}

	@PreDestroy
	public void shutdown() {
		forceFlush();
		scheduler.shutdown();
	}

	private void doFlush() {
		flushLock.lock();
		try {
			File storeFile = storeRegistry.storeFile();
			MemoryStore store = storeRegistry.currentStore();
			if (store == null || store.selfPersisting()) {
				log.warn("[MEMORY] 向量存储尚未初始化或引擎自持久化（服务端引擎），跳过文件持久化");
				return;
			}
			Path targetPath = storeFile.toPath();
			Path tmpPath = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");

			store.exportTo(tmpPath.toFile());

			rotateBackups(targetPath);

			Files.move(tmpPath, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

			log.debug("[MEMORY] 向量存储已持久化: {}", targetPath);
		}
		catch (Exception e) {
			log.error("[MEMORY] 向量存储持久化失败: {}", e.getMessage(), e);
		}
		finally {
			flushLock.unlock();
		}
	}

	private void rotateBackups(Path targetPath) throws IOException {
		Path lastBackup = targetPath.resolveSibling(targetPath.getFileName() + ".bak" + MAX_BACKUPS);
		if (Files.exists(lastBackup)) {
			Files.delete(lastBackup);
		}
		for (int i = MAX_BACKUPS - 1; i >= 1; i--) {
			Path src = targetPath.resolveSibling(targetPath.getFileName() + ".bak" + i);
			if (Files.exists(src)) {
				Files.move(src, targetPath.resolveSibling(targetPath.getFileName() + ".bak" + (i + 1)),
						StandardCopyOption.REPLACE_EXISTING);
			}
		}
		if (Files.exists(targetPath)) {
			Files.copy(targetPath, targetPath.resolveSibling(targetPath.getFileName() + ".bak1"),
					StandardCopyOption.REPLACE_EXISTING);
		}
	}

}
