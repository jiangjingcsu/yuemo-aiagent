package com.yuemo.ai.chat.infrastructure.sandbox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.StreamType;
import com.yuemo.ai.chat.infrastructure.sandbox.exception.SandboxConnectionException;

import lombok.extern.slf4j.Slf4j;

/**
 * Docker 沙箱服务（infrastructure 层，负责 Linux 容器隔离执行的 IO 封装）。
 * <p>
 * 在 docker-java 之上封装沙箱执行的最小闭环： 镜像保障（{@link #ensureImageAvailable}）→ 创建并启动容器（
 * {@link #createContainer}）→ 容器内执行命令（{@link #exec}，分离 stdout/stderr、支持超时）→ 清理容器（
 * {@link #stopAndRemove}）。 一个会话对应一个独立容器，实现工具运行的隔离环境。
 * </p>
 *
 * <p>
 * <b>设计取舍</b>：本类只做「容器级 IO」，不掺入任何工具语义（bash/powershell 的命令前缀、编码兜底、ANSI 剥离等）。 容器内默认 UTF-8
 * 输出，无需 {@code AbstractShellExecutor} 那套 GBK/UTF-16 降级逻辑； 这部分在工具链接入沙箱分支时再决定是否复用。
 * </p>
 *
 * <p>
 * <b>关于 Docker 连接</b>：Windows Docker Desktop 默认走
 * npipe（{@code npipe:////./pipe/dockerDesktopLinuxEngine}）， 未设置 {@code DOCKER_HOST}
 * 时需显式指定。<b>ponytail:</b> PoC 阶段先不引入 Spring 配置绑定，通过静态工厂 {@link #connect()} 读取
 * {@code DOCKER_HOST} 环境变量，缺省回退到 Docker Desktop 的 npipe 端点； 后续接入工具链时再迁移到
 * {@code ToolConfigPort} 配置项。
 * </p>
 */
@Slf4j
public class DockerSandboxService {

	/** Docker API 客户端（由 {@link #connect()} 或构造器注入） */
	private final DockerClient docker;

	/** 沙箱通用设置（镜像、容器内工作区根目录） */
	private final SandboxSettings settings;

	/**
	 * 沙箱通用设置。
	 *
	 * @param image 容器镜像（如 {@code ubuntu:22.04} / {@code alpine}）
	 * @param workspaceRoot 容器内工作区根目录（如 {@code /workspace}），作为 exec 默认工作目录
	 */
	public record SandboxSettings(String image, String workspaceRoot) {
	}

	/**
	 * 单次容器命令执行结果。
	 *
	 * @param exitCode 进程退出码（0=成功）
	 * @param stdout 标准输出（UTF-8）
	 * @param stderr 标准错误（UTF-8）
	 * @param timedOut 是否因超时被截断
	 */
	public record ExecResult(int exitCode, String stdout, String stderr, boolean timedOut) {
	}

	/**
	 * 构造器：显式注入 DockerClient 与设置（便于测试与后续 Spring 装配）。
	 * @param docker Docker API 客户端
	 * @param settings 沙箱设置
	 */
	public DockerSandboxService(DockerClient docker, SandboxSettings settings) {
		this.docker = docker;
		this.settings = settings;
	}

	/**
	 * 静态工厂：连接 Docker 守护进程。
	 * <p>
	 * 优先读取 {@code DOCKER_HOST} 环境变量；未设置时回退到 Docker Desktop 的 npipe 端点。
	 * </p>
	 * @return 已连接的 DockerClient
	 * @throws SandboxConnectionException 连接失败时抛出
	 */
	public static DockerClient connect() {
		return ConnectionConfig.createClient();
	}

	/**
	 * 确保镜像可用（不存在则拉取）。
	 * @param image 镜像名（可为 null/空，缺省用 settings.image）
	 */
	public void ensureImageAvailable(String image) {
		String resolved = (image == null || image.isBlank()) ? settings.image() : image;
		try {
			if (!imageInspectable(resolved)) {
				log.info("[sandbox] 拉取镜像: {}", resolved);
				docker.pullImageCmd(resolved).start().awaitCompletion();
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("拉取镜像被中断: " + resolved, e);
		}
	}

	/** 检查镜像是否已存在（inspect 成功即存在）。 */
	private boolean imageInspectable(String image) {
		try {
			docker.inspectImageCmd(image).exec();
			return true;
		}
		catch (Exception e) {
			return false;
		}
	}

	/**
	 * 创建并启动一个沙箱容器（保持后台运行以便后续 exec）。
	 * @param containerName 容器名（需全局唯一，建议含 sessionId）
	 * @param image 镜像名（null/空用 settings.image）
	 * @param mountBinds 宿主机→容器 bind mount 列表（如 {@code D:\proj -> /workspace}）
	 * @return 容器 ID
	 */
	public String createContainer(String containerName, String image, List<Bind> mountBinds) {
		String resolved = (image == null || image.isBlank()) ? settings.image() : image;
		try {
			HostConfig hostConfig = HostConfig.newHostConfig();
			if (mountBinds != null && !mountBinds.isEmpty()) {
				hostConfig.withBinds(mountBinds);
			}
			CreateContainerResponse created = docker.createContainerCmd(resolved)
				.withName(containerName)
				.withWorkingDir(settings.workspaceRoot())
				.withHostConfig(hostConfig)
				// 保持后台运行，后续通过 exec 进入容器执行命令
				.withCmd("sh", "-c", "while :; do sleep 3600; done")
				.exec();
			docker.startContainerCmd(created.getId()).exec();
			log.info("[sandbox] 容器已创建并启动: id={} name={}", created.getId(), containerName);
			return created.getId();
		}
		catch (Exception e) {
			throw new IllegalStateException("创建沙箱容器失败: " + containerName, e);
		}
	}

	/**
	 * 确保沙箱容器处于运行状态（三态判断：复用/重启/新建）。
	 * <p>
	 * 解决容器名冲突问题：上次 JVM 非正常退出时 shutdown hook 未执行，同名容器残留， 直接 {@code createContainerCmd} 会返回
	 * 409 Conflict。本方法先按容器名查状态：
	 * </p>
	 * <ul>
	 * <li>RUNNING：直接复用，返回容器 ID</li>
	 * <li>STOPPED：{@code docker start} 重启后返回容器 ID</li>
	 * <li>NOT_FOUND：走 {@link #createContainer} 新建</li>
	 * </ul>
	 * <p>
	 * ponytail: 用 {@code listContainersCmd} 而非 {@code inspectContainerCmd} 查状态，避免
	 * docker-java 在 Windows 上反序列化 HostConfig.Binds 时因盘符冒号冲突报错（已知 bug）。
	 * </p>
	 * @param containerName 容器名
	 * @param image 镜像名（null/空用 settings.image，仅新建时生效）
	 * @param mountBinds bind mount 列表（仅新建时生效，复用/重启沿用原容器配置）
	 * @return 容器 ID
	 */
	public String ensureContainerRunning(String containerName, String image, List<Bind> mountBinds) {
		Container container = findContainerByName(containerName);
		if (container == null) {
			return createContainer(containerName, image, mountBinds);
		}
		if ("running".equals(container.getState())) {
			log.info("[sandbox] 容器已在运行,复用: id={} name={}", container.getId(), containerName);
			return container.getId();
		}
		log.info("[sandbox] 容器已停止,重启: name={}", containerName);
		docker.startContainerCmd(containerName).exec();
		log.info("[sandbox] 容器已重启: id={} name={}", container.getId(), containerName);
		return container.getId();
	}

	/**
	 * 按容器名查询容器信息（包含状态和 ID，不含 HostConfig.Binds，避免 Windows 反序列化问题）。
	 * @param containerName 容器名
	 * @return 容器对象，不存在返回 null
	 */
	private Container findContainerByName(String containerName) {
		List<Container> containers = docker.listContainersCmd()
			.withShowAll(true)
			.withFilter("name", List.of(containerName))
			.exec();
		return containers.isEmpty() ? null : containers.get(0);
	}

	/**
	 * 在容器内执行命令（分离 stdout/stderr，支持超时）。
	 * @param containerId 容器 ID
	 * @param command 要执行的 shell 命令（经 {@code sh -c} 运行）
	 * @param timeoutMs 超时毫秒数（小于等于 0 用默认 60s）
	 * @return 执行结果
	 */
	public ExecResult exec(String containerId, String command, long timeoutMs) {
		long effectiveTimeout = Math.max(1, timeoutMs > 0 ? timeoutMs : 60_000L);
		try {
			ExecCreateCmdResponse exec = docker.execCreateCmd(containerId)
				.withAttachStdout(true)
				.withAttachStderr(true)
				.withCmd("sh", "-c", command)
				.exec();
			String execId = exec.getId();

			OutputCollector collector = new OutputCollector();
			boolean finished = docker.execStartCmd(execId)
				.exec(collector)
				.awaitCompletion(effectiveTimeout, TimeUnit.MILLISECONDS);
			if (!finished) {
				collector.close();
				log.warn("[sandbox] 命令超时: {}ms,清理容器内残留进程", effectiveTimeout);
				killExecProcess(containerId, execId);
				return new ExecResult(-1, collector.stdout(), collector.stderr(), true);
			}
			int exitCode = docker.inspectExecCmd(execId).exec().getExitCode();
			return new ExecResult(exitCode, collector.stdout(), collector.stderr(), false);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("容器内命令执行被中断", e);
		}
		catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	/**
	 * 清理超时 exec 在容器内残留的进程（sh 及其子进程）。
	 * <p>
	 * docker exec 超时后,attach 会话断开但容器内进程继续运行（非终端模式不响应 SIGHUP）。 本方法通过
	 * {@code inspectExecCmd} 获取 exec 的 PID,另起 exec 执行
	 * {@code kill -9 <pid> && pkill -P <pid>} 清理 sh 进程及其子进程。 清理失败仅
	 * warn,不影响主流程（最坏情况是容器内累积少量孤儿进程,重启容器可彻底清理）。
	 * </p>
	 * @param containerId 容器 ID
	 * @param execId 超时的 exec ID
	 */
	private void killExecProcess(String containerId, String execId) {
		try {
			var inspect = docker.inspectExecCmd(execId).exec();
			Integer pid = inspect.getPid();
			if (pid == null || pid <= 0) {
				return;
			}
			// kill -9 <pid>: kill sh 进程；pkill -P <pid>: kill sh 的子进程（command）
			String killCmd = "kill -9 " + pid + " 2>/dev/null; pkill -P " + pid + " 2>/dev/null; true";
			ExecCreateCmdResponse killExec = docker.execCreateCmd(containerId)
				.withAttachStdout(false)
				.withAttachStderr(false)
				.withCmd("sh", "-c", killCmd)
				.exec();
			docker.execStartCmd(killExec.getId()).start().awaitCompletion(2, TimeUnit.SECONDS);
			log.info("[sandbox] 超时进程已清理: pid={} execId={}", pid, execId);
		}
		catch (Exception e) {
			log.warn("[sandbox] 清理超时进程失败(容器内可能残留孤儿进程): execId={}", execId, e);
		}
	}

	/**
	 * 停止并删除容器（workspace 删除时调用，彻底清理容器层）。
	 * @param containerId 容器 ID
	 */
	public void stopAndRemove(String containerId) {
		try {
			docker.removeContainerCmd(containerId).withForce(true).withRemoveVolumes(true).exec();
			log.info("[sandbox] 容器已清理: {}", containerId);
		}
		catch (Exception e) {
			log.warn("[sandbox] 容器清理失败(可能已不存在): {}", containerId, e);
		}
	}

	/**
	 * 只停止容器不删除（JVM 退出时调用，保留容器层供下次 restart 复用状态）。
	 * @param containerId 容器 ID
	 */
	public void stopContainer(String containerId) {
		try {
			docker.stopContainerCmd(containerId).withTimeout(5).exec();
			log.info("[sandbox] 容器已停止(保留容器层): {}", containerId);
		}
		catch (Exception e) {
			log.warn("[sandbox] 容器停止失败(可能已不存在): {}", containerId, e);
		}
	}

	/**
	 * 收集单个 exec 的 stdout/stderr 帧（docker exec 输出按 {@link Frame} 分块异步到达）。
	 * <p>
	 * {@code onNext} 在 docker-java 的读线程回调，{@code stdout}/{@code stderr} 追加帧负载（UTF-8 解码）。
	 * </p>
	 */
	private static final class OutputCollector extends ResultCallback.Adapter<Frame> {

		private final StringBuilder stdout = new StringBuilder();

		private final StringBuilder stderr = new StringBuilder();

		@Override
		public void onNext(Frame frame) {
			String payload = new String(frame.getPayload(), StandardCharsets.UTF_8);
			if (frame.getStreamType() == StreamType.STDOUT) {
				stdout.append(payload);
			}
			else if (frame.getStreamType() == StreamType.STDERR) {
				stderr.append(payload);
			}
		}

		String stdout() {
			return stdout.toString();
		}

		String stderr() {
			return stderr.toString();
		}

	}

}