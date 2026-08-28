package com.yuemo.ai.chat.domain.model.capability.content;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 目录指纹计算工具 —— 统计单个目录的 mtime/大小/文件数，供动态感知比对。
 * <p>
 * 单次遍历目录（不递归，仅统计该目录直接包含的常规文件）：目录不存在返回 {@link ContentFingerprint#EMPTY}。
 * 不限制目录深度（skill/agent/rules/yuemo.md 目录通常很小，直接文件为主）；若未来目录庞大需限制深度，在此处加
 * {@code Files.walk(dir, depth)} 即可（设计文档 §8.1 边界）。
 * </p>
 * <p>
 * 目录 mtime 在文件增删时会刷新，文件内容修改其自身 mtime 也会变化，因此目录 mtime（含其下文件变更）已能捕捉
 * 增删改；再叠加文件大小/数量增强变化检测可靠性。过滤隐藏文件（以 “.” 开头）。
 * </p>
 */
public final class ContentFingerprintScanner {

	private ContentFingerprintScanner() {
		// 工具类，禁止实例化
	}

	/**
	 * 计算单个目录的指纹。
	 * @param dir 目标目录；为 null 或不存在时返回 {@link ContentFingerprint#EMPTY}
	 * @return 该目录的指纹（含目录 mtime、常规文件大小之和、文件数）
	 */
	public static ContentFingerprint fingerprint(Path dir) {
		if (dir == null || !Files.isDirectory(dir)) {
			return ContentFingerprint.EMPTY;
		}
		long dirMtime = mtimeMillis(dir);
		AtomicLong size = new AtomicLong(0L);
		AtomicLong count = new AtomicLong(0L);
		try (var stream = Files.list(dir)) {
			stream.filter(Files::isRegularFile).filter(p -> !p.getFileName().toString().startsWith(".")).forEach(p -> {
				count.incrementAndGet();
				size.addAndGet(fileSizeQuietly(p));
			});
		}
		catch (IOException e) {
			// 目录遍历失败（罕见权限/IO）按空指纹兜底，避免动态感知抛异常阻断请求；无需日志，静默降级
			return ContentFingerprint.EMPTY;
		}
		return new ContentFingerprint(dirMtime, size.get(), count.get());
	}

	/** 目录自身 mtime（epoch millis），取失败返回 0。 */
	private static long mtimeMillis(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		}
		catch (IOException e) {
			return 0L;
		}
	}

	/**
	 * 计算单个文件的内容差异指纹（用于 mcp.json 等单文件兜底感知）。
	 * <p>
	 * 文件不存在或读取失败返回 {@link ContentFingerprint#EMPTY}。统计文件 mtime 与大小——文件内容修改其 mtime
	 * 与大小即变化（文件级无需文件数维度，fileCount 固定为存在性标识）。
	 * </p>
	 * @param file 目标常规文件；为 null 或不存在时返回 {@link ContentFingerprint#EMPTY}
	 * @return 文件指纹（mtime + 大小；存在时 fileCount=1）
	 */
	public static ContentFingerprint fingerprintFile(Path file) {
		if (file == null || !Files.isRegularFile(file)) {
			return ContentFingerprint.EMPTY;
		}
		return new ContentFingerprint(mtimeMillis(file), fileSizeQuietly(file), 1L);
	}

	/** 文件字节数，读取失败返回 0（单文件失败不阻断整体指纹）。 */
	private static long fileSizeQuietly(Path file) {
		try {
			return Files.size(file);
		}
		catch (IOException e) {
			return 0L;
		}
	}

}