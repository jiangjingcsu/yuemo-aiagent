package com.yuemo.ai.chat.infrastructure.layout;

import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * 工作区运行时数据目录名转义规则（infra 层内部工具类）。
 * <p>
 * 将 cwd 转义为可作为文件系统目录名的字符串：所有非 {@code [a-zA-Z0-9]} 字符替换为 {@code -}， 超过
 * {@value #MAX_LENGTH} 时截断并追加 hash 后缀，避免文件系统路径长度限制。
 * </p>
 * <p>
 * 这是文件系统需求（jsonl 实现下需要把 cwd 转义为目录名），sqlite 等其他存储介质实现不需要。 因此归属 infrastructure 层，不泄露到
 * domain 层。
 * </p>
 * <p>
 * 示例：{@code D:\anti_workspace\yuemo-chat-demo -> D--anti-workspace-yuemo-chat-demo}
 * </p>
 */
public final class WorkspaceDirNaming {

	/** 转义后目录名最大长度 */
	static final int MAX_LENGTH = 200;

	/** Base36 编码基数（[0-9a-z]） */
	private static final int RADIX_BASE36 = 36;

	/** 非字母数字字符正则 */
	private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-zA-Z0-9]");

	private WorkspaceDirNaming() {
		// 工具类，禁止实例化
	}

	/**
	 * 将 cwd 转义为项目目录名。
	 * @param cwd 工作目录路径
	 * @return 转义后的目录名（仅含字母数字和连字符）
	 */
	public static String sanitize(Path cwd) {
		if (cwd == null) {
			throw new IllegalArgumentException("cwd 不能为空");
		}
		String raw = cwd.toAbsolutePath().normalize().toString();
		String sanitized = NON_ALPHANUMERIC.matcher(raw).replaceAll("-");
		if (sanitized.length() <= MAX_LENGTH) {
			return sanitized;
		}
		// ponytail: 截断 + hash 后缀
		String hash = Integer.toString(Math.abs(raw.hashCode()), RADIX_BASE36);
		return sanitized.substring(0, MAX_LENGTH) + "-" + hash;
	}

}
