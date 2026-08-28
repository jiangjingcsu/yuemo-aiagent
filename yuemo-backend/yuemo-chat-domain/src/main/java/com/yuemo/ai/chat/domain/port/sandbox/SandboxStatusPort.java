package com.yuemo.ai.chat.domain.port.sandbox;

import java.nio.file.Path;
import java.time.Instant;

/**
 * 沙箱可用性状态端口（domain 定义，infra 实现）。
 * <p>
 * 供接口层读取沙箱的「开关状态 + Docker 可达性 + 安装/启动状态」。domain 只定义契约，实际探测由 infra 的
 * {@code SandboxContainerManager} 在启动时执行并缓存结果。
 * </p>
 *
 * @param enabled 沙箱总开关是否开启（实时读配置）
 * @param available Docker 守护进程是否可达（启动探测结果）
 * @param message 不可达时的失败原因；可用时为 null
 * @param checkedAt 探测时间；未探测时为 null
 * @param installed Docker Desktop 是否已安装（探测失败时区分「未安装」与「未运行」）
 * @param starting 是否正在自动拉起 Docker Desktop（探测失败后自动启动中）
 */
public interface SandboxStatusPort {

	/** 沙箱可用性状态值对象。 */
	record SandboxStatus(boolean enabled, boolean available, String message, Instant checkedAt, boolean installed,
			boolean starting) {
	}

	/** 返回当前沙箱可用性状态。 */
	SandboxStatus status();

	/**
	 * 确保指定 workspace 的沙箱容器就绪（复用/重启/新建），在 admitPrompt 时调用。
	 * <p>
	 * 沙箱 enabled 时才调用。失败抛运行时异常，调用方应捕获转为业务异常阻止 LLM 流启动。
	 * </p>
	 * @param workspaceRoot workspace 根目录（容器复用 key）
	 */
	void ensureSandboxReady(Path workspaceRoot);

	/**
	 * 删除指定 workspace 的沙箱容器（stop + rm），在 workspace 删除时调用。
	 * <p>
	 * 容器不存在时静默返回，不抛异常。
	 * </p>
	 * @param workspaceRoot workspace 根目录
	 */
	void removeSandbox(Path workspaceRoot);

}