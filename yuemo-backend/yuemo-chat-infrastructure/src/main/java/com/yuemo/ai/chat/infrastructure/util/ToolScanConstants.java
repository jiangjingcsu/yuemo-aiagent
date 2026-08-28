package com.yuemo.ai.chat.infrastructure.util;

import java.util.Set;

/**
 * 工具扫描相关常量（infrastructure 层，供 Glob/Grep 等文件扫描执行器复用）。
 * <p>
 * 集中管理工具扫描时跳过的目录名，消除原 {@code GlobToolExecutor} 与 {@code GrepToolExecutor} 中的重复定义。
 * </p>
 */
public final class ToolScanConstants {

	/** 工具扫描时跳过的目录名（版本控制、构建产物、IDE 配置、Python 缓存等） */
	public static final Set<String> SKIP_DIRS = Set.of(".git", ".svn", ".hg", "node_modules", "target", "build",
			".idea", ".vscode", "__pycache__");

	private ToolScanConstants() {
	}

}
