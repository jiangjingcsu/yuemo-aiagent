package com.yuemo.ai.chat.infrastructure.sandbox;

import java.nio.file.Path;

import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.ExecResult;

/**
 * 本地命令执行的回退策略（沙箱开关关闭时由调用方提供）。
 * <p>
 * {@link SandboxContainerManager#execUnified} 内部判断 {@code sandbox.enabled}：
 * </p>
 * <ul>
 * <li>enabled=true：走 Docker 沙箱分支（容器内 exec）</li>
 * <li>enabled=false：调用本接口执行本地命令（调用方封装 ProcessBuilder 逻辑）</li>
 * </ul>
 * <p>
 * 设计意图：把 enabled 判断下沉到 {@link SandboxContainerManager}，工具执行器（AbstractShellExecutor /
 * SkillShellExecutor）只需调 {@code execUnified} 并传入各自的本地执行逻辑， 不再感知沙箱开关状态。本地执行逻辑因 shell
 * 类型（bash/powershell/cmd）而异，由调用方通过 lambda 提供本接口实现。
 * </p>
 */
@FunctionalInterface
public interface LocalExecFallback {

	/**
	 * 在宿主机本地执行命令。
	 * @param workdir 宿主机工作目录
	 * @param command 已处理的命令字符串（含 shell 前缀包装，由调用方 prepareCommand 完成）
	 * @param timeoutMs 超时毫秒数
	 * @return 统一的执行结果（exitCode/stdout/stderr/timedOut），与沙箱分支返回类型一致
	 */
	ExecResult exec(Path workdir, String command, long timeoutMs);

}
