package com.yuemo.ai.chat.infrastructure.util;

import java.util.Locale;

/**
 * 系统环境工具（infrastructure 层，与业务逻辑无关的通用系统判断）。
 * <p>
 * 集中管理操作系统判断等通用方法，消除 {@code System.getProperty("os.name")} 重复散落问题。 供 infrastructure 层的
 * MCP 客户端、Shell 执行器、Skill 执行器等复用。
 * </p>
 * <p>
 * <b>分层归属</b>：系统类型判断是纯基础设施关注点（与领域逻辑无关），故放 infrastructure 层。 domain 层不依赖 infra，如需系统判断应由
 * infra 注入。
 * </p>
 */
public final class SystemUtils {

	/** 缓存的 os.name 小写值（JVM 启动后不变，避免每次调用重复读取） */
	private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

	private SystemUtils() {
	}

	/**
	 * 判断当前 JVM 是否运行在 Windows 系统。
	 * @return os.name 包含 "win" 返回 true
	 */
	public static boolean isWindows() {
		return OS_NAME.contains("win");
	}

	/**
	 * 判断当前 JVM 是否运行在 macOS 系统。
	 * @return os.name 包含 "mac" 返回 true
	 */
	public static boolean isMac() {
		return OS_NAME.contains("mac");
	}

}
