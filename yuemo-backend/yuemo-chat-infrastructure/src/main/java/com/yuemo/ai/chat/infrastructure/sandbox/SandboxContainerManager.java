package com.yuemo.ai.chat.infrastructure.sandbox;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Volume;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.ExecResult;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.SandboxSettings;
import com.yuemo.ai.chat.infrastructure.sandbox.exception.SandboxConnectionException;

import jakarta.annotation.PostConstruct;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 沙箱容器管理器（infrastructure 层，按 workspace 复用容器的生命周期中枢）。
 * <p>
 * 负责「容器复用 + 路径翻译 + 命令执行」三件事：
 * </p>
 * <ul>
 * <li><b>容器复用</b>：以宿主机 workspace cwd 为 key，一个 workspace 对应一个常驻容器。首次使用时创建（bind mount
 * workspace cwd 到容器内 {@code workspaceRoot}），后续复用同一容器，保留容器内文件状态。</li>
 * <li><b>路径翻译</b>：把宿主机 {@code workdir} 相对 workspace cwd 的偏移拼接到容器内 workspaceRoot
 * 下，得到容器内工作目录， 命令以 {@code cd "<容器内工作目录>" && ...} 包装执行。</li>
 * <li><b>命令执行</b>：委托 {@link DockerSandboxService#exec} 分离 stdout/stderr、支持超时。</li>
 * </ul>
 *
 * <p>
 * <b>懒连接</b>：不注入已连接的 {@link DockerClient}，而在首次创建容器时才连接 Docker 守护进程（读当前
 * {@code ToolConfigPort.sandbox} 配置）。避免「沙箱未启用且未装 Docker」时应用启动失败——本 manager 是 Spring bean，
 * 但连接失败仅影响真正走沙箱分支的调用。
 * </p>
 *
 * <p>
 * <b>领域 ID 隔离</b>：executor 层不透传 sessionId，故容器复用 key 取 workspace cwd（同一 workspace 的所有会话共享
 * 一个容器，bind mount 同一目录），实际效果与「按工作区隔离」等价。
 * </p>
 *
 * <p>
 * ponytail: workspace→容器映射用 {@link ConcurrentHashMap}，无锁复用；容器清理依赖应用退出时 JVM hook（见
 * {@link #cleanupAll}）。若未来需要按会话隔离，仅需把 key 从 Path 换成 sessionId 即可，本类其余逻辑不变。
 * </p>
 */
@Slf4j
@Component
public class SandboxContainerManager implements SandboxStatusPort {

	/** workspace cwd → 容器 ID 的复用映射 */
	private final Map<Path, String> containers = new ConcurrentHashMap<>();

	/**
	 * per-workspace 容器创建锁（避免不同 session 并发 admitPrompt 时 createContainer 409 冲突）。
	 * <p>
	 * runtimeRegistry 的 busy 检查是 per-session,不同 session 同 workspace 可并发 admitPrompt,
	 * 两个线程同时 cache miss → 同时 createContainer → 409。本锁按 workspace key 隔离,同一 workspace
	 * 串行创建, 不同 workspace 不阻塞。 对齐 {@code YuemoMcpClientManager} 的 per-name 锁模式。
	 * </p>
	 */
	private final Map<Path, ReentrantLock> containerLocks = new ConcurrentHashMap<>();

	/** 容器名前缀（Docker 容器名需唯一且不含特殊字符） */
	private static final String NAME_PREFIX = "yuemo-sandbox-";

	/** 配置端口（懒读 image/workspaceRoot，支持全局即时生效） */
	private final ToolConfigPort config;

	/** 懒初始化的 Docker 沙箱服务 */
	private volatile DockerSandboxService sandbox;

	/**
	 * 懒初始化锁，保证并发下只连接一次。
	 * <p>
	 * 选 {@link ReentrantLock} 而非 {@code synchronized}：本服务运行在虚拟线程池上， {@code synchronized}
	 * 在持锁阻塞时会 pin 虚拟线程到载体线程，{@link ReentrantLock} 不触发 pinning。
	 * </p>
	 */
	private final ReentrantLock sandboxLock = new ReentrantLock();

	/** 启动探测结果：Docker 可达性（available/message/checkedAt/installed/starting），enabled 实时读配置 */
	private final AtomicReference<SandboxStatus> probe = new AtomicReference<>(
			new SandboxStatus(false, false, "未探测", null, false, false));

	/** 探测重试次数（daemon 启动初期 npipe 可能偶发超时，重试避免误判触发自动拉起） */
	private static final int PROBE_MAX_RETRIES = 3;

	/** 探测重试间隔（毫秒） */
	private static final long PROBE_RETRY_INTERVAL_MS = 3000L;

	/**
	 * 构造器（Spring 装配）。
	 * @param config 工具配置端口，懒读沙箱配置
	 */
	public SandboxContainerManager(ToolConfigPort config) {
		this.config = config;
		Runtime.getRuntime().addShutdownHook(new Thread(this::cleanupAll, "sandbox-container-cleanup"));
	}

	/**
	 * 启动探测 Docker 可达性（D2：不可达仅 warn 降级，不 fail-fast）。
	 * <p>
	 * 沙箱开关开启时探测一次并缓存结果；开关关闭时直接标记"未启用"。 探测结果仅用于状态展示，不改变运行时懒连接行为—— 实际执行仍由
	 * {@link #sandboxService()} 懒连接 + 捕获 {@link SandboxConnectionException}。
	 * </p>
	 * <p>
	 * 沙箱开关开启时，探测逻辑异步派发到虚拟线程，不阻塞应用启动。Docker 未启动时 npipe 连接可能卡数秒~数十秒， 同步探测会让整个 Spring Boot
	 * 启动卡死；异步化后启动立即返回，探测结果在后台填充到 {@link #probe}。 探测未完成期间 {@link #status()} 返回
	 * available=false（"未探测"），前端展示"未探测"状态，符合语义。
	 * </p>
	 */
	@PostConstruct
	void probeSandbox() {
		if (!Boolean.TRUE.equals(config.sandbox().enabled())) {
			probe.set(new SandboxStatus(false, false, "沙箱未启用", null, false, false));
			return;
		}
		// 异步探测 Docker 可达性，避免 npipe 连接阻塞应用启动
		Thread.startVirtualThread(this::probeDockerAsync);
	}

	/**
	 * 异步探测 Docker 可达性（由 {@link #probeSandbox()} 派发到虚拟线程）。
	 * <p>
	 * 探测成功/失败都写入 {@link #probe}，不影响应用启动。复用 {@link #sandboxService()} 的懒连接, 避免
	 * {@code DockerSandboxService.connect()} 创建游离 {@code DockerClient} 导致连接池泄漏。
	 * </p>
	 * <p>
	 * 探测成功后异步预热镜像,避免首次 {@code admitPrompt} 阻塞在 {@code ensureImageAvailable} 的
	 * {@code pullImageCmd.awaitCompletion()}（无超时,大镜像可能卡数分钟）。预热失败不影响运行, 首次使用时
	 * {@code ensureImageAvailable} 会重试拉取。
	 * </p>
	 * <p>
	 * 探测失败时先重试 {@code PROBE_MAX_RETRIES} 次（间隔 3 秒），避免 daemon 启动初期 npipe 偶发超时导致误判。
	 * 重试耗尽后才尝试自动拉起 Docker Desktop（{@link #tryAutoStartDocker()}），已安装则线程安全启动并轮询等待 daemon
	 * 就绪，启动过程中标记 starting=true 供前端感知。
	 * </p>
	 */
	private void probeDockerAsync() {
		for (int attempt = 1; attempt <= PROBE_MAX_RETRIES; attempt++) {
			try {
				DockerSandboxService svc = sandboxService();
				probe.set(new SandboxStatus(true, true, null, Instant.now(), true, false));
				log.info("[sandbox] 沙箱已启用且 Docker 可用");
				// 异步预热镜像,避免首次 admitPrompt 阻塞在镜像拉取
				Thread.startVirtualThread(() -> {
					try {
						svc.ensureImageAvailable(config.sandbox().image());
						log.info("[sandbox] 镜像预热完成: {}", config.sandbox().image());
					}
					catch (Exception e) {
						log.warn("[sandbox] 镜像预热失败(不影响运行,首次使用时会重试): {}", e.getMessage());
					}
				});
				return;
			}
			catch (SandboxConnectionException e) {
				if (attempt < PROBE_MAX_RETRIES) {
					log.warn("[sandbox] 沙箱探测连接失败(第{}/{}次),{}秒后重试: {}", attempt, PROBE_MAX_RETRIES,
							PROBE_RETRY_INTERVAL_MS / 1000, e.getMessage());
					try {
						Thread.sleep(PROBE_RETRY_INTERVAL_MS);
					}
					catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						return;
					}
				}
				else {
					log.warn("[sandbox] 沙箱已启用但 Docker 不可用(重试{}次后仍失败): {}, 尝试自动启动", PROBE_MAX_RETRIES, e.getMessage());
					tryAutoStartDocker();
				}
			}
		}
	}

	/**
	 * Docker 不可达时尝试自动拉起 Docker Desktop。
	 * <p>
	 * 先检测是否安装 Docker Desktop（{@link DockerDesktopLauncher#isInstalled()}），已安装则自动拉起
	 * （{@link DockerDesktopLauncher#startAndWait()}，线程安全）并轮询等待 daemon 就绪。 启动过程中通过
	 * {@link #probe} 标记 starting=true，供前端感知「正在启动」状态并弹提示框。
	 * </p>
	 */
	private void tryAutoStartDocker() {
		boolean installed = DockerDesktopLauncher.isInstalled();
		if (!installed) {
			probe.set(new SandboxStatus(true, false, "Docker Desktop 未安装", Instant.now(), false, false));
			log.warn("[sandbox] Docker Desktop 未安装,无法自动启动");
			return;
		}
		probe.set(new SandboxStatus(true, false, "正在启动 Docker Desktop...", Instant.now(), true, true));
		boolean started = DockerDesktopLauncher.startAndWait();
		if (started) {
			probe.set(new SandboxStatus(true, true, null, Instant.now(), true, false));
			log.info("[sandbox] Docker Desktop 自动启动成功,沙箱可用");
		}
		else {
			probe.set(new SandboxStatus(true, false, "Docker Desktop 启动超时,请手动启动后刷新", Instant.now(), true, false));
			log.warn("[sandbox] Docker Desktop 自动启动失败");
		}
	}

	@Override
	public SandboxStatus status() {
		boolean enabled = Boolean.TRUE.equals(config.sandbox().enabled());
		if (!enabled) {
			return new SandboxStatus(false, false, "沙箱未启用", null, false, false);
		}
		SandboxStatus p = probe.get();
		return new SandboxStatus(true, p.available(), p.message(), p.checkedAt(), p.installed(), p.starting());
	}

	/**
	 * 在指定 workspace 的沙箱容器内执行命令。
	 * <p>
	 * 首次调用时创建/复用该 workspace 的容器并建立 bind mount；随后把工作目录翻译为容器内路径后执行。
	 * </p>
	 * @param workspaceRoot 宿主机 workspace cwd（容器复用 key 与路径翻译基准）
	 * @param hostWorkdir 宿主机工作目录（须在 workspaceRoot 之下）
	 * @param command 待执行的 shell 命令（在容器内工作目录下执行）
	 * @param timeoutMs 超时毫秒数
	 * @return 原始执行结果（exitCode/stdout/stderr/timedOut）
	 * @throws SandboxConnectionException Docker 不可用或连接失败
	 */
	public ExecResult exec(Path workspaceRoot, Path hostWorkdir, String command, long timeoutMs) {
		String containerId = containerFor(workspaceRoot);
		String containerWorkdir = translate(workspaceRoot, hostWorkdir);
		String wrapped = "cd \"" + containerWorkdir + "\" && " + command;
		return sandboxService().exec(containerId, wrapped, timeoutMs);
	}

	/**
	 * 统一命令执行入口（内部判断沙箱开关，enabled=true 走沙箱，enabled=false 走本地 fallback）。
	 * <p>
	 * 把 enabled 判断从工具执行器下沉到本方法，调用方只需调 execUnified 并传入本地执行 fallback， 不再感知沙箱开关状态。沙箱分支的
	 * Docker 异常（连接失败/容器操作失败/Docker 挂掉）统一转为
	 * {@link BusinessException}({@link AppError#SANDBOX_UNAVAILABLE})，让调用方按业务异常处理。
	 * </p>
	 * @param workspaceRoot 宿主机 workspace cwd（容器复用 key 与路径翻译基准）
	 * @param hostWorkdir 宿主机工作目录（须在 workspaceRoot 之下）
	 * @param command 已处理的命令字符串（含 shell 前缀包装，由调用方 prepareCommand 完成）
	 * @param timeoutMs 超时毫秒数
	 * @param fallback 沙箱关闭时的本地执行回退策略（由调用方提供 lambda）
	 * @return 统一的执行结果（exitCode/stdout/stderr/timedOut）
	 * @throws BusinessException 沙箱 enabled 但 Docker 不可用时抛出（errorCode=SANDBOX_UNAVAILABLE）
	 */
	public ExecResult execUnified(Path workspaceRoot, Path hostWorkdir, String command, long timeoutMs,
			LocalExecFallback fallback) {
		if (!Boolean.TRUE.equals(config.sandbox().enabled())) {
			return fallback.exec(hostWorkdir, command, timeoutMs);
		}
		try {
			return exec(workspaceRoot, hostWorkdir, command, timeoutMs);
		}
		catch (RuntimeException e) {
			// 沙箱分支异常（Docker 连接失败/容器操作失败/Docker 挂掉/命令执行异常），统一转沙箱不可用
			throw new BusinessException(AppError.SANDBOX_UNAVAILABLE, e.getMessage());
		}
	}

	/**
	 * 获取指定 workspace 的容器（信任缓存，exec 路径用；admitPrompt 已通过 ensureSandboxReady 确保就绪）。
	 * <p>
	 * 缓存未命中时加 per-key 锁串行创建,避免不同 session 并发 admitPrompt 时 createContainer 409 冲突。 持锁后
	 * double-check 缓存,可能已被前一个持锁线程创建。
	 * </p>
	 */
	private String containerFor(Path workspaceRoot) {
		Path key = workspaceRoot.toAbsolutePath().normalize();
		String cached = containers.get(key);
		if (cached != null) {
			return cached;
		}
		ReentrantLock lock = lockFor(key);
		lock.lock();
		try {
			cached = containers.get(key);
			if (cached != null) {
				return cached;
			}
			String containerId = ensureContainerRunning(key);
			containers.put(key, containerId);
			return containerId;
		}
		finally {
			lock.unlock();
		}
	}

	/** 获取指定 workspace key 的容器创建锁（懒初始化，per-key 隔离）。 */
	private ReentrantLock lockFor(Path key) {
		return containerLocks.computeIfAbsent(key, k -> new ReentrantLock());
	}

	@Override
	public void ensureSandboxReady(Path workspaceRoot) {
		// 每次 admitPrompt 都查 Docker 实际状态，不信任内存缓存：
		// 容器可能被外部 stop/rm（用户手动清理、磁盘工具等），缓存命中但容器已不存在会导致工具执行时才报错。
		Path key = workspaceRoot.toAbsolutePath().normalize();
		ReentrantLock lock = lockFor(key);
		lock.lock();
		try {
			String containerId = ensureContainerRunning(key);
			containers.put(key, containerId);
		}
		finally {
			lock.unlock();
		}
	}

	/**
	 * 确保指定 workspace 的沙箱容器运行（三态判断：复用 running / 重启 stopped / 新建 not_found）。
	 * <p>
	 * 容器名按 workspace cwd 的 hashCode 确定，上次 JVM 非正常退出时同名容器可能残留，
	 * {@link DockerSandboxService#ensureContainerRunning} 会先查实际状态再决定复用/重启/新建。
	 * </p>
	 * @param workspaceRoot workspace 根目录（已 normalize）
	 * @return 容器 ID
	 */
	private String ensureContainerRunning(Path workspaceRoot) {
		DockerSandboxService svc = sandboxService();
		ToolConfigPort.Sandbox cfg = config.sandbox();
		svc.ensureImageAvailable(cfg.image());
		String hostPath = workspaceRoot.toString().replace('\\', '/');
		Bind bind = new Bind(hostPath, new Volume(cfg.workspaceRoot()));
		String containerName = NAME_PREFIX + Integer.toUnsignedString(workspaceRoot.hashCode(), 36);
		log.info("[sandbox] 确保 workspace={} 沙箱容器运行, bind {} -> {}", workspaceRoot, hostPath, cfg.workspaceRoot());
		return svc.ensureContainerRunning(containerName, cfg.image(), List.of(bind));
	}

	/**
	 * 把宿主机工作目录翻译为容器内工作目录。
	 * <p>
	 * 容器内路径 = {@code workspaceRoot} + (hostWorkdir -. workspaceRoot)。若 hostWorkdir 不在
	 * workspaceRoot 之下（如绝对路径越出工作区），容器内无法访问该目录，回退到 workspaceRoot 本身。
	 * </p>
	 */
	private String translate(Path workspaceRoot, Path hostWorkdir) {
		Path root = workspaceRoot.toAbsolutePath().normalize();
		Path workdir = hostWorkdir.toAbsolutePath().normalize();
		Path containerPath;
		if (workdir.startsWith(root)) {
			Path relative = root.relativize(workdir);
			containerPath = toContainerPath(relative);
		}
		else {
			log.warn("[sandbox] workdir 越出 workspace({}), 回退到 workspace 根: {}", workdir, root);
			containerPath = Path.of("");
		}
		return config.sandbox().workspaceRoot().replace('\\', '/') + "/" + containerPath;
	}

	/** 把相对路径转成容器内路径（保持分隔符为 /，根返回空 Path）。 */
	private Path toContainerPath(Path relative) {
		if (relative.toString().isEmpty()) {
			return Path.of("");
		}
		return relative;
	}

	/** 懒连接 Docker 沙箱服务（线程安全，只连一次）。 */
	private DockerSandboxService sandboxService() {
		DockerSandboxService svc = sandbox;
		if (svc == null) {
			sandboxLock.lock();
			try {
				svc = sandbox;
				if (svc == null) {
					ToolConfigPort.Sandbox cfg = config.sandbox();
					svc = new DockerSandboxService(DockerSandboxService.connect(),
							new SandboxSettings(cfg.image(), cfg.workspaceRoot()));
					sandbox = svc;
				}
			}
			finally {
				sandboxLock.unlock();
			}
		}
		return svc;
	}

	@Override
	public void removeSandbox(Path workspaceRoot) {
		Path key = workspaceRoot.toAbsolutePath().normalize();
		String containerName = NAME_PREFIX + Integer.toUnsignedString(key.hashCode(), 36);
		containers.remove(key);
		try {
			// 按容器名删除（removeContainerCmd 同时接受 id 和 name），即使缓存未命中（如 JVM 重启后）也能清理
			sandboxService().stopAndRemove(containerName);
			log.info("[sandbox] workspace={} 的容器已删除: name={}", workspaceRoot, containerName);
		}
		catch (Exception e) {
			log.warn("[sandbox] workspace={} 容器删除失败: {}", workspaceRoot, e.getMessage());
		}
	}

	/**
	 * 停止所有已创建的沙箱容器（JVM 退出时由 shutdown hook 调用）。
	 * <p>
	 * 只 stop 不 rm，保留容器层供下次启动 restart 复用状态（容器内安装的包等）。 workspace 删除时的彻底清理走
	 * {@link #removeSandbox}。
	 * </p>
	 */
	void cleanupAll() {
		containers.forEach((workspace, containerId) -> {
			try {
				sandboxService().stopContainer(containerId);
				log.info("[sandbox] workspace={} 的容器已停止: {}", workspace, containerId);
			}
			catch (Exception e) {
				log.warn("[sandbox] workspace={} 容器停止失败: {}", workspace, e.getMessage());
			}
		});
		containers.clear();
	}

}