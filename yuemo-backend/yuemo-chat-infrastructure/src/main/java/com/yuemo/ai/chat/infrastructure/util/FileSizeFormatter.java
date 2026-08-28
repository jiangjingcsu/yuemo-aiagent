package com.yuemo.ai.chat.infrastructure.util;

/**
 * 文件大小格式化工具（infrastructure 层，供文件读写执行器复用）。
 * <p>
 * 集中管理字节数到人类可读字符串的格式化逻辑，统一 {@code FileReadToolExecutor} 与 {@code FileEditToolExecutor}
 * 的输出格式（带 1 位小数）。
 * </p>
 */
public final class FileSizeFormatter {

	private FileSizeFormatter() {
	}

	/**
	 * 格式化字节数为人类可读字符串（带 1 位小数）。
	 * @param bytes 字节数
	 * @return 如 "1.5 KB"、"2.3 MB"
	 */
	public static String formatSize(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format("%.1f KB", bytes / 1024.0);
		}
		return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
	}

}
