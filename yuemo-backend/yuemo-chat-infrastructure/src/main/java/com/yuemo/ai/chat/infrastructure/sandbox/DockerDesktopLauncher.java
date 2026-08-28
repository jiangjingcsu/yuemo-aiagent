package com.yuemo.ai.chat.infrastructure.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import com.github.dockerjava.api.DockerClient;
import com.yuemo.ai.chat.infrastructure.sandbox.exception.SandboxConnectionException;

import lombok.extern.slf4j.Slf4j;

/**
 * Docker Desktop 启动器（infrastructure 层，负责本机 Docker 程序的安装检测与线程安全拉起）。
 * <p>
 * 解决「沙箱已启用但 Docker Desktop 未运行」的冷启动问题：程序启动探测到 Docker daemon 不可达时， 先检测是否安装了 Docker
 * Desktop，已安装则自动拉起并轮询等待 daemon 就绪，避免用户手动启动。
 * </p>
 *
 * <p>
 * <b>线程安全</b>：用 {@link ReentrantLock} + {@link AtomicBoolean} 保证同一时刻只有一个线程执行拉起， 其他并发线程检测到
 * {@code starting=true} 后直接进入等待轮询，不重复启动进程。
 * </p>
 *
 * <p>
 * <b>安装检测</b>：Windows 上从 {@code ProgramFiles} 环境变量推导 Docker Desktop 可执行文件路径， 辅以
 * {@code where docker} 命令检测 docker CLI 是否在 PATH 中。两者任一命中即视为已安装。
 * </p>
 *
 * <p>
 * ponytail: 检测与启动逻辑均为静态方法，无状态依赖，不需要 Spring 管理。非 Windows 平台
 * {@link #findDockerDesktopExe()} 返回 null，{@link #startAndWait()} 直接返回 false（暂不支持自动启动）。
 * </p>
 */
@Slf4j
public final class DockerDesktopLauncher {

	/** Docker Desktop 可执行文件相对路径（相对于 ProgramFiles 根目录） */
	private static final String DOCKER_DESKTOP_RELATIVE = "Docker\\Docker\\Docker Desktop.exe";

	/** Docker daemon 就绪轮询间隔 */
	private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);

	/** Docker daemon 就绪等待超时（Docker Desktop 冷启动通常需要 15~30 秒，留足余量） */
	private static final Duration READY_TIMEOUT = Duration.ofSeconds(60);

	/** 启动锁：保证同一时刻只有一个线程执行 Docker Desktop 拉起（虚拟线程友好，不触发 pinning） */
	private static final ReentrantLock START_LOCK = new ReentrantLock();

	/** 是否正在启动 Docker Desktop（防止多线程重复拉起进程） */
	private static final AtomicBoolean STARTING = new AtomicBoolean(false);

	private DockerDesktopLauncher() {
	}

	/**
	 * 检测本机是否安装了 Docker。
	 * <p>
	 * 优先检查 Docker Desktop 可执行文件是否存在（Windows），辅以 {@code where docker}/{@code which docker}
	 * 检测 docker CLI 是否在 PATH 中。两者任一命中即视为已安装。
	 * </p>
	 * @return true=已安装 Docker
	 */
	public static boolean isInstalled() {
		return findDockerDesktopExe() != null || dockerCliAvailable();
	}

	/**
	 * 当前是否正在启动 Docker Desktop（供状态查询使用）。
	 * @return true=有线程正在拉起 Docker Desktop
	 */
	public static boolean isStarting() {
		return STARTING.get();
	}

	/**
	 * 线程安全地启动 Docker Desktop 并轮询等待 daemon 就绪。
	 * <p>
	 * 调用流程：先检测 daemon 是否已就绪（可能其他线程刚启动成功）-> 检测是否正在启动 -> 加锁拉起进程 -> 轮询等待 daemon 就绪（每 2 秒
	 * ping 一次，最多 60 秒）。
	 * </p>
	 * <p>
	 * 线程安全保证：{@link #START_LOCK} 确保只有一个线程执行 {@code ProcessBuilder.start()}，
	 * {@link #STARTING} 标记让并发线程跳过拉起直接进入等待轮询。
	 * </p>
	 * @return true=Docker daemon 已就绪（启动成功或本就已运行）；false=未安装或启动超时
	 */
	public static boolean startAndWait() {
		// 快速路径：daemon 可能已被其他线程启动成功
		if (tryConnect()) {
			return true;
		}
		// 有其他线程正在拉起，直接等待 daemon 就绪
		if (STARTING.get()) {
			log.info("[sandbox] Docker Desktop 正在被其他线程启动,等待 daemon 就绪");
			return waitForDaemon(READY_TIMEOUT);
		}

		START_LOCK.lock();
		try {
			// double-check：获取锁期间 daemon 可能已被其他线程启动
			if (tryConnect()) {
				return true;
			}
			if (STARTING.get()) {
				return waitForDaemon(READY_TIMEOUT);
			}

			Path exe = findDockerDesktopExe();
			if (exe == null) {
				log.warn("[sandbox] 未找到 Docker Desktop 可执行文件,无法自动启动");
				return false;
			}

			STARTING.set(true);
			try {
				log.info("[sandbox] 正在启动 Docker Desktop: {}", exe);
				new ProcessBuilder(exe.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
					.redirectError(ProcessBuilder.Redirect.DISCARD)
					.start();
				// Docker Desktop 是 GUI 程序，start() 不阻塞，进程持续运行

				boolean ready = waitForDaemon(READY_TIMEOUT);
				if (ready) {
					log.info("[sandbox] Docker Desktop 已启动且 daemon 就绪");
				}
				else {
					log.warn("[sandbox] Docker Desktop 启动后 daemon 等待超时({}s)", READY_TIMEOUT.getSeconds());
				}
				return ready;
			}
			finally {
				STARTING.set(false);
			}
		}
		catch (IOException e) {
			log.error("[sandbox] 启动 Docker Desktop 失败", e);
			return false;
		}
		finally {
			START_LOCK.unlock();
		}
	}

	/**
	 * 查找 Docker Desktop 可执行文件路径（Windows）。
	 * <p>
	 * 从 {@code ProgramFiles}/{@code ProgramFiles(x86)} 环境变量推导，辅以 C/D 盘常见路径。
	 * 命中第一个存在的可执行文件即返回。
	 * </p>
	 * @return Docker Desktop 可执行文件路径，未找到返回 null
	 */
	static Path findDockerDesktopExe() {
		List<String> candidates = new ArrayList<>();
		addIfPresent(candidates, System.getenv("ProgramFiles"));
		addIfPresent(candidates, System.getenv("ProgramFiles(x86)"));
		candidates.add("C:\\Program Files");
		candidates.add("D:\\Program Files");
		for (String base : candidates) {
			if (base == null || base.isBlank()) {
				continue;
			}
			Path exe = Path.of(base, DOCKER_DESKTOP_RELATIVE);
			if (Files.isExecutable(exe)) {
				return exe;
			}
		}
		return null;
	}

	/**
	 * 检测 docker CLI 是否在 PATH 中（{@code where docker} / {@code which docker}）。
	 * <p>
	 * 辅助安装检测：Docker Desktop 安装后会将 docker CLI 添加到 PATH。即使可执行文件路径不在 常见位置，CLI 可用也说明 Docker
	 * 已安装。
	 * </p>
	 * @return true=docker 命令在 PATH 中
	 */
	private static boolean dockerCliAvailable() {
		String finder = isWindows() ? "where" : "which";
		try {
			Process proc = new ProcessBuilder(finder, "docker").redirectErrorStream(true).start();
			boolean finished = proc.waitFor(5, TimeUnit.SECONDS);
			return finished && proc.exitValue() == 0;
		}
		catch (IOException e) {
			return false;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	/**
	 * 尝试连接 Docker daemon（创建并 ping DockerClient，成功后立即关闭）。
	 * @return true=daemon 已就绪
	 */
	private static boolean tryConnect() {
		try {
			DockerClient client = ConnectionConfig.createClient();
			client.close();
			return true;
		}
		catch (SandboxConnectionException e) {
			return false;
		}
		catch (Exception e) {
			log.debug("[sandbox] 尝试连接 Docker daemon 时异常: {}", e.getMessage());
			return false;
		}
	}

	/**
	 * 轮询等待 Docker daemon 就绪（每 {@link #POLL_INTERVAL} 秒 ping 一次，超时返回 false）。
	 * @param timeout 等待超时
	 * @return true=daemon 就绪；false=超时
	 */
	private static boolean waitForDaemon(Duration timeout) {
		long deadline = System.currentTimeMillis() + timeout.toMillis();
		while (System.currentTimeMillis() < deadline) {
			if (tryConnect()) {
				return true;
			}
			try {
				Thread.sleep(POLL_INTERVAL.toMillis());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return false;
	}

	private static boolean isWindows() {
		return System.getProperty("os.name").toLowerCase().contains("win");
	}

	private static void addIfPresent(List<String> list, String value) {
		if (value != null && !value.isBlank()) {
			list.add(value);
		}
	}

}
