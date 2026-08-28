package com.yuemo.ai.chat.infrastructure.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import lombok.extern.slf4j.Slf4j;

/**
 * 原子文件写入工具（合并 4 个 Repository 的 atomicWrite / ensureDirectoryExists 重复实现）。
 * <p>
 * 统一规则：先写 {@code *.tmp} 临时文件 -> 再用 {@code Files.move ATOMIC_MOVE REPLACE_EXISTING} 原子替换；
 * 异常时清理临时文件。 字符集统一 UTF-8（消除原 YuemoJsonlWorkspaceRepository /
 * YuemoJsonPreferencesRepository 用平台默认字符集的隐患）。
 * </p>
 * <p>
 * <b>并发安全</b>：内部按目标文件路径（normalize 后）维护独立的 {@link ReentrantLock}， 保证同一文件的写入串行化，避免 Windows
 * 上并发 {@code Files.move} 导致 {@code AccessDeniedException}。选 ReentrantLock 而非
 * synchronized： 本服务运行在虚拟线程池上，synchronized 在持锁阻塞时会 pin 虚拟线程到载体线程， ReentrantLock 不触发
 * pinning。
 * </p>
 * <p>
 * ponytail: 工具类承载无状态的纯函数 IO 操作，未来若需更复杂的写入策略（fsync、权限位保留等）可在此类扩展。
 * </p>
 */
@Slf4j
public final class AtomicFileWriter {

	/** JSON 配置扩展名（仅此类文件覆盖做备份，排除 events.jsonl 等流式/高频与一次性快照） */
	private static final String JSON_EXTENSION = ".json";

	/** 备份文件后缀：{@code <目标名>.bak}，保留覆盖前的上一有效版本 */
	private static final String BACKUP_SUFFIX = ".bak";

	/**
	 * 按目标文件路径隔离的锁表，保证同一文件的写入串行化。
	 * <p>
	 * ponytail: 锁条目永不移除，对于 snapshots/{uuid}.json 等一次性写入的文件会累积锁对象。 每把 ReentrantLock 约 48
	 * 字节，桌面应用单次运行数千个快照约几十 KB，可接受。 若未来需要清理，需在 unlock 后用 hasQueuedThreads 守卫 + CAS
	 * remove，避免竞态。
	 * </p>
	 */
	private static final ConcurrentHashMap<Path, ReentrantLock> PATH_LOCKS = new ConcurrentHashMap<>();

	private AtomicFileWriter() {
		// 工具类，禁止实例化
	}

	/** 确保目录存在，不存在则递归创建 */
	public static void ensureDirectoryExists(Path dir) throws IOException {
		if (!Files.exists(dir)) {
			Files.createDirectories(dir);
		}
	}

	/**
	 * 原子写入文本：先写临时文件 {@code <target>.<uuid>.tmp}，再原子替换目标文件。异常时清理临时文件。
	 * <p>
	 * 临时文件名含 UUID 后缀，避免并发写入同一目标文件时临时文件内容交叉损坏。 按目标路径加锁，保证同一文件的写-替换操作串行化（策略 B 兜底）。
	 * </p>
	 * @param target 目标文件路径
	 * @param content 文本内容（UTF-8 编码）
	 */
	public static void atomicWrite(Path target, String content) throws IOException {
		ReentrantLock lock = PATH_LOCKS.computeIfAbsent(target.normalize(), k -> new ReentrantLock());
		lock.lock();
		try {
			backupIfCurrentVersionExist(target);
			Path tempFile = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
			try {
				Files.writeString(tempFile, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
						StandardOpenOption.TRUNCATE_EXISTING);
				Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (IOException e) {
				Files.deleteIfExists(tempFile);
				throw e;
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 原子写入字节（二进制文件，如本地媒体文件）：先写临时文件 {@code <target>.<uuid>.tmp}，再原子替换目标文件。 异常时清理临时文件。
	 * <p>
	 * 与 {@link #atomicWrite(Path, String)} 共用同一套按目标路径隔离的锁表与 tmp + ATOMIC_MOVE 策略，
	 * 保证读取方永远不会读到半写文件。不做 {@code .json} 备份（媒体文件为一次性写入、从不覆盖，走
	 * {@code backupIfCurrentVersionExist} 无意义）。
	 * </p>
	 * @param target 目标文件路径
	 * @param content 字节内容
	 */
	public static void atomicWrite(Path target, byte[] content) throws IOException {
		ReentrantLock lock = PATH_LOCKS.computeIfAbsent(target.normalize(), k -> new ReentrantLock());
		lock.lock();
		try {
			Path tempFile = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
			try {
				Files.write(tempFile, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
				Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (IOException e) {
				Files.deleteIfExists(tempFile);
				throw e;
			}
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 结构化 JSON 配置覆盖前，把当前有效版本备份到同名 {@code .bak}（保留上一版本，便于误写/异常覆盖后找回）。
	 * <p>
	 * 仅对<b>已存在</b>且文件名为 {@code .json}
	 * 结尾的目标做备份：事件流（events.jsonl）、一次性快照（新文件不存在）等不备份，避免高频全量复制 IO。 备份失败不影响本次写入（降级为跳过备份并告警）。
	 * </p>
	 * @param target 即将被覆盖的目标文件
	 */
	private static void backupIfCurrentVersionExist(Path target) {
		if (!target.getFileName().toString().endsWith(JSON_EXTENSION) || !Files.isRegularFile(target)) {
			return;
		}
		Path backup = target.resolveSibling(target.getFileName() + BACKUP_SUFFIX);
		try {
			Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e) {
			log.warn("备份 {} 失败（不影响本次写入）: {}", target, e.getMessage());
		}
	}

}
