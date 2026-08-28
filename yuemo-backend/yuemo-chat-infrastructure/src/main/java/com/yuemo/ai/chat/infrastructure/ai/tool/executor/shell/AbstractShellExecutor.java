package com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Autowired;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ShellOutput;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.ExecResult;
import com.yuemo.ai.chat.infrastructure.sandbox.SandboxContainerManager;
import com.yuemo.ai.chat.infrastructure.util.ShellIoUtils;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;

import lombok.extern.slf4j.Slf4j;

/**
 * Shell 命令执行器抽象基类（合并 BashToolExecutor / PowerShellToolExecutor 的公共 IO 逻辑）。
 * <p>
 * 承担公共流程：workdir 解析 → timeout 解析 → ProcessBuilder 启动 → 异步并行读 stdout/stderr → 超时控制 →
 * 退出码拼接 → 返回 ToolExecutionResult(text, ShellOutput)。 子类只需提供 shell 命令前缀（{@link #shellCommand()}）、
 * Shell 名称（{@link #shellName()}）和可选的命令预处理 hook（{@link #prepareCommand(String)}）。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（进程启动、流捕获、超时控制），不含任何领域决策逻辑 （参数校验、路径安全、硬黑名单已在
 * domain 层 Policy 完成）。 子类的 {@code execute(D, ctx)} 通过 {@code switch} 穷尽匹配各自的 sealed Decision
 * 子类型，提取 command/workdir/timeout 后调 {@link #runShellCommand} 执行。
 * </p>
 *
 * <p>
 * 编码处理（对齐 opencode + claude code，修复 Windows 中文系统乱码）：
 * </p>
 * <ul>
 * <li>子进程环境变量强制 UTF-8：{@code PYTHONIOENCODING=utf-8}、{@code LANG=en_US.UTF-8}、
 * {@code LC_ALL=en_US.UTF-8}（对支持环境变量的程序生效，如 Python、Node、Linux 子进程）</li>
 * <li>输出解码：BOM 检测 -> 严格 UTF-8 字节序列验证 -> 失败降级 GBK（兼容 Windows 中文系统原生工具）</li>
 * <li>ANSI 转义序列剥离：剥离 PowerShell 7.2+ 简洁错误视图输出的颜色码（如 ESC[31;1m）， 避免污染 LLM 输入</li>
 * <li>stdout 与 stderr 分离捕获（对齐 opencode），结构化结果通过 {@link ToolExecutionResult} 携带返回给前端</li>
 * </ul>
 *
 * <p>
 * 执行流程：
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["runShellCommand(command, workdir, timeout, ctx)"] --> B["resolveWorkingDir(workdir, cwd)"]
 *     B -- 非目录 --> B2["返回错误: workdir 不是有效目录"]
 *     B -- 有效目录 --> C["解析 effectiveTimeoutMs（读 ToolConfigPort.Bash）"]
 *     C --> D["ProcessBuilder(shellCommand + prepareCommand(command)) + stdin=DISCARD"]
 *     D --> E["环境变量强制 UTF-8 + 启动"]
 *     E --> F["异步并行读 stdout/stderr(各 maxOutputBytes 上限)"]
 *     F --> G["waitFor(effectiveTimeoutMs)"]
 *     G -- 超时 --> H["destroyForcibly + 返回超时错误"]
 *     G -- 完成 --> I["join 获取 stdout/stderr + exitValue"]
 *     I --> J["返回 ToolExecutionResult(text, ShellOutput)"]
 * ```
 * @formatter:on
 *
 * @param <D> 工具决策类型（BashDecision / PowerShellDecision）
 */
@Slf4j
public abstract class AbstractShellExecutor<D extends Decision> implements ToolExecutor<D> {

	/**
	 * 强制 UTF-8 输出的子进程环境变量（对齐 opencode/claude code 的 UTF-8 默认假设）。
	 * <p>
	 * 对支持环境变量的程序生效：Python（PYTHONIOENCODING）、Linux/Unix 程序（LANG/LC_ALL）。 Windows 原生 .exe（如
	 * wsl.exe、ipconfig）按控制台编码输出，不响应这些变量，靠 {@link ShellIoUtils} 的 GBK 降级兜底。
	 * </p>
	 */
	private static final Map<String, String> UTF8_ENV_OVERRIDES = Map.of("PYTHONIOENCODING", "utf-8", "LANG",
			"en_US.UTF-8", "LC_ALL", "en_US.UTF-8");

	/**
	 * 子进程 stdin 的空设备路径（对齐 opencode stdin=ignore）。
	 * <p>
	 * 不能用 {@link ProcessBuilder.Redirect#DISCARD}：其 {@code type()} 返回 {@code WRITE}， 只能用于
	 * {@code redirectOutput}/{@code redirectError}，传给 {@code redirectInput} 会抛
	 * {@code IllegalArgumentException: Redirect invalid for reading: WRITE}。 改用
	 * {@link ProcessBuilder.Redirect#from(File)} 包装空设备，{@code type()} 返回 {@code READ}，
	 * 子进程读 stdin 立即收到 EOF，不挂起、不阻塞。
	 * </p>
	 */
	private static final File NULL_DEVICE = new File(SystemUtils.isWindows() ? "NUL" : "/dev/null");

	/**
	 * Shell 输出读取专用虚拟线程池。
	 * <p>
	 * stdout/stderr 读取是阻塞 IO,用虚拟线程池避免占用 ForkJoinPool.commonPool 导致其他并行任务饥饿。 虚拟线程极轻量,阻塞 IO
	 * 场景下比平台线程池更高效。Bean 销毁时通过 {@link #destroy()} 关闭。
	 * </p>
	 */
	private final ExecutorService streamIoExecutor = Executors.newVirtualThreadPerTaskExecutor();

	/**
	 * 沙箱容器管理器（Spring 注入）。
	 * <p>
	 * 沙箱开关（{@code ToolConfigPort.sandbox().enabled()}）开启时，{@link #runShellCommand}
	 * 委托本管理器在 Docker 容器内执行；关闭时走内部 {@link #runNative} 本地进程分支。本字段由 Spring 注入始终非 null
	 * （{@link SandboxContainerManager} 为 {@code @Component}，懒连接 Docker，不依赖沙箱是否启用）。
	 * </p>
	 */
	@Autowired
	protected SandboxContainerManager sandboxContainerManager;

	// 取消进程注册表（ponytail: 收拢到 ToolExecutor.onCancel 统一契约后，不在 runNative 内
	// 直接 cancellation.whenComplete——改用 per-call 注册表 + onCancel 覆写。key=toolUseId：
	// 工具并行执行时同一 executor 实例会被多个虚拟线程并发 execute，实例字段会互相覆盖（A 的进程被杀
	// 不到、B 的受影响），按调用 id 隔离天然并发安全。天花板：进程已退出时 destroyForcibly 为 no-op
	// （Process 契约），迟到触发安全）
	private final ConcurrentHashMap<String, Process> activeProcesses = new ConcurrentHashMap<>();

	@Override
	public void onCancel(ToolExecutionContext ctx) {
		String callId = ctx.request().toolUseId();
		Process process = activeProcesses.remove(callId);
		if (process != null) {
			process.destroyForcibly();
		}
	}

	/**
	 * Shell 命令前缀（不含 command 本身），如 ["bash", "-c"] 或 ["pwsh", "-NoProfile",
	 * "-EncodedCommand"]。
	 * <p>
	 * PowerShell 子类可返回启动期探测后缓存的字段，避免每次调用重复探测。
	 * </p>
	 * @return Shell 命令前缀
	 */
	protected abstract List<String> shellCommand();

	/** Shell 名称，用于错误信息（如 "bash" / "powershell"） */
	protected abstract String shellName();

	/**
	 * 命令预处理 hook（默认原样返回）。
	 * <p>
	 * 子类可覆盖以注入 shell 特有的命令前缀（如 PowerShell 的 UTF-8 控制台编码设置 + Base64 编码）。 在
	 * {@link #runShellCommand} 中调用，处理后的命令传给 {@link ProcessBuilder}。
	 * </p>
	 * <p>
	 * ponytail: 不引入新的"shell 类型枚举"判断分支，由子类自行覆盖，保持模板方法模式纯度。
	 * </p>
	 * @param command 原始命令字符串
	 * @return 处理后的命令字符串（可能与原始相同）
	 */
	protected String prepareCommand(String command) {
		return command;
	}

	/**
	 * 执行 Shell 命令的公共流程（workdir 解析 → timeout 解析 → ProcessBuilder 启动 → 异步读流 → 超时控制 → 返回
	 * ToolExecutionResult）。
	 * <p>
	 * 子类的 {@code execute(D, ctx)} 通过 {@code switch} 穷尽匹配各自 sealed Decision 的
	 * ExecuteCommand 子类型， 提取 command/workdir/timeout 后调本方法。
	 * </p>
	 * @param command 已通过 Policy 硬黑名单检查的命令字符串（非空）
	 * @param workdir 可选工作目录字符串（null/空用 Session.cwd；相对路径从 Session.cwd 解析；绝对路径直接使用）
	 * @param timeout 可选超时毫秒数（null/0 用默认；超过 maxTimeout 截断）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 * <p>
	 * <b>取消天花板（ponytail）</b>：取消令牌仅对本地 native 分支生效（onCancel 经 per-call 注册表 destroyForcibly
	 * 杀子进程）。沙箱分支（Docker exec）不响应取消——容器内进程会跑到自身超时；后续 接入 Docker API 的 {@code kill exec}
	 * 后再补齐。另：Windows 下 destroyForcibly 不保证杀孙进程 （无进程组语义），与超时路径行为一致，如需进程组级终止需引入 tree-kill
	 * 类工具。
	 * </p>
	 */
	protected ToolExecutionResult runShellCommand(String command, String workdir, Long timeout,
			ToolExecutionContext ctx) {
		Path cwd = ctx.request().workspace().cwd();

		// 1. workdir 解析（Files.isDirectory IO 检查，放 executor 不放 Policy）
		Path workingDir = resolveWorkingDir(workdir, cwd);
		if (workingDir == null) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: workdir 不是有效目录: " + workdir);
		}

		log.info("[{}] cwd={} 执行命令: {}", shellName(), workingDir, command);

		// 2. timeout 解析（需读 ToolConfigPort.Bash 配置，放 executor 不放 Policy）
		long timeoutMs = timeout == null ? 0L : timeout;
		ToolConfigPort.Bash bashConfig = ctx.toolConfigPort().bash();
		long effectiveTimeoutMs;
		if (timeoutMs <= 0) {
			effectiveTimeoutMs = bashConfig.defaultTimeout();
		}
		else {
			effectiveTimeoutMs = Math.min(timeoutMs, bashConfig.maxTimeout());
		}
		// 至少 1ms，避免传 0 给 waitFor（waitFor(0, ...) 表示不等待）
		effectiveTimeoutMs = Math.max(1, effectiveTimeoutMs);

		// 3. 统一执行入口（enabled 判断下沉到 SandboxContainerManager.execUnified）
		// 沙箱分支异常由 execUnified 转 BusinessException；本地分支异常由 runNative 抛
		// IllegalStateException
		// 取消令牌 + toolUseId：传给本地分支的 runNative（沙箱分支不响应取消，见方法尾部天花板注释）
		CompletableFuture<Void> cancellation = ctx.cancellation();
		final String toolUseId = ctx.request().toolUseId();
		ShellOutcome result;
		try {
			ExecResult execResult = sandboxContainerManager.execUnified(cwd, workingDir, prepareCommand(command),
					effectiveTimeoutMs, (localWorkdir, cmd, localTimeout) -> toExecResult(
							runNative(cmd, localWorkdir, localTimeout, maxOutputBytes(), cancellation, toolUseId)));
			result = new ShellOutcome(execResult.exitCode(), execResult.stdout(), execResult.stderr(),
					execResult.timedOut(), false);
		}
		catch (BusinessException e) {
			// 沙箱不可用（execUnified 转换的 BusinessException）
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, e.getMessage());
		}
		catch (IllegalStateException e) {
			// 本地执行异常（runNative 抛出，如 shell 未安装）
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "错误: " + e.getMessage());
		}

		// 4. 格式化结果（超时/取消是失败，正常/非零退出码是成功）
		if (result.timedOut()) {
			// 超时或取消是失败（EXECUTION_FAILED）：partial stdout/stderr 已在文本中体现，不携带 structured
			// （对齐失败短路语义--失败不携带 structured payload）
			ShellOutput partialOutput = new ShellOutput(result.stdout(), result.stderr(), -1, true, result.truncated(),
					result.truncated());
			String text = cancellation.isDone() ? formatCancelledOutput(partialOutput)
					: formatTimeoutOutput(partialOutput);
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, text);
		}
		// exitCode≠0 也是 SUCCESS（对齐 opencode：bash 工具成功执行了命令，退出码非零是 LLM 需要的业务结果）
		ShellOutput shellOutput = new ShellOutput(result.stdout(), result.stderr(), result.exitCode(), false,
				result.truncated(), result.truncated());
		return ToolExecutionResult.success(shellOutput, List.of(new ToolTextContent(formatSuccessOutput(shellOutput))));
	}

	/**
	 * 本地进程执行（沙箱开关关闭时的 native 分支）。
	 * <p>
	 * 用 {@link ProcessBuilder} 启动本地子进程，异步并行读 stdout/stderr（各限 {@code maxOutputBytes} 字节），
	 * 支持超时控制。编码处理（BOM 检测/UTF-8 严格验证/UTF-16 启发式/GBK 降级 + ANSI 剥离）在此完成——这是本地子进程
	 * 特有的兜底，沙箱分支（容器内 UTF-8）无需。
	 * </p>
	 * @param command 已处理的命令（含 shell 前缀包装）
	 * @param workdir 宿主机工作目录
	 * @param timeoutMs 超时毫秒数
	 * @param maxOutputBytes 单流(stdout/stderr)输出捕获上限字节
	 * @param cancellation 取消令牌（本地分支感知取消：登记进程供 onCancel 杀、waitFor 后 isDone 兜底）
	 * @param toolUseId 工具调用 ID（进程注册表 key，per-call 隔离并发）
	 * @return 原始执行结果
	 */
	private ShellOutcome runNative(String command, Path workdir, long timeoutMs, int maxOutputBytes,
			CompletableFuture<Void> cancellation, String toolUseId) {
		List<String> cmd = new ArrayList<>(shellCommand());
		cmd.add(command);
		Process process = null;
		try {
			// stdin 重定向到空设备，对齐 opencode stdin=ignore，避免子进程等待输入导致挂起
			ProcessBuilder pb = new ProcessBuilder(cmd).directory(workdir.toFile())
				.redirectInput(ProcessBuilder.Redirect.from(NULL_DEVICE));
			// 不再 redirectErrorStream(true)：分离 stdout/stderr，对齐 opencode
			// 强制子进程 UTF-8 输出（对支持环境变量的程序生效）
			Map<String, String> env = pb.environment();
			env.putAll(UTF8_ENV_OVERRIDES);
			process = pb.start();
			// 登记到 per-call 注册表：同 toolUseId 的 onCancel（令牌点亮线程）可拿到本进程 destroyForcibly
			activeProcesses.put(toolUseId, process);

			// 异步并行读 stdout 和 stderr，各自限制 maxOutputBytes 字节（默认 1MB，对齐 opencode）
			// 使用虚拟线程池执行阻塞 IO,避免占用 ForkJoinPool.commonPool
			var stdoutStream = process.getInputStream();
			var stderrStream = process.getErrorStream();
			CompletableFuture<CapturedOutput> stdoutFuture = CompletableFuture
				.supplyAsync(() -> captureStream(stdoutStream, maxOutputBytes), streamIoExecutor);
			CompletableFuture<CapturedOutput> stderrFuture = CompletableFuture
				.supplyAsync(() -> captureStream(stderrStream, maxOutputBytes), streamIoExecutor);

			// 超时控制 + 取消控制（取消与超时共用 kill/收流路径，文案在 runShellCommand 区分）
			// 兜底 destroyForcibly 的必要性：若取消发生在「统一挂点已触发 onCancel」之后而进程尚未
			// put 进注册表（execute 刚开始），onCancel remove 拿到 null，本处 isDone 判定为 true 负责杀；
			// 若进程已注册且被 onCancel 杀掉，此处再 destroyForcibly 是 no-op（Process 契约），防御性保留
			boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
			if (!finished || cancellation.isDone()) {
				process.destroyForcibly();
				// 显式取消输出读取 future，避免依赖进程销毁间接触发流关闭
				stdoutFuture.cancel(true);
				stderrFuture.cancel(true);
				CapturedOutput partialStdout = safeJoin(stdoutFuture);
				CapturedOutput partialStderr = safeJoin(stderrFuture);
				boolean truncated = partialStdout.truncated() || partialStderr.truncated();
				return new ShellOutcome(-1, partialStdout.text(), partialStderr.text(), true, truncated);
			}

			CapturedOutput stdout = stdoutFuture.join();
			CapturedOutput stderr = stderrFuture.join();
			// exitValue 在 waitFor 返回 true 后调用安全,但进程可能被异步 destroy,兜底处理
			int exitCode;
			try {
				exitCode = process.exitValue();
			}
			catch (IllegalThreadStateException ex) {
				exitCode = -1;
				log.warn("[SHELL] 进程在 waitFor 后仍未终止,exitCode 兜底为 -1", ex);
			}
			boolean truncated = stdout.truncated() || stderr.truncated();
			return new ShellOutcome(exitCode, stdout.text(), stderr.text(), false, truncated);
		}
		catch (IOException e) {
			throw new IllegalStateException("启动 " + shellName() + " 失败（可能系统未安装 " + shellName() + "）: " + e.getMessage(),
					e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("命令执行被中断: " + e.getMessage(), e);
		}
		finally {
			// 清理注册表：无论正常/超时/取消/异常完成，remove 保证不泄漏（onCancel 内 remove 返回 null
			// 时进程已在这里被清除，不会重复操作）
			activeProcesses.remove(toolUseId);
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

	/**
	 * 单流输出捕获上限字节（默认 1MB，对齐 opencode）。由子类/配置决定，默认取 1MB。
	 * <p>
	 * ponytail: 本方法将「输出上限」从策略实现中解耦，便于沙箱/本地实现统一受
	 * {@code ToolConfigPort.Bash.maxOutputBytes} 约束；当前默认 1MB，后续可接入配置端口。
	 * </p>
	 * @return 单流输出捕获上限字节
	 */
	protected int maxOutputBytes() {
		return 1024 * 1024;
	}

	/**
	 * 捕获单个输出流（stdout 或 stderr），限制最大 {@code maxOutputBytes} 字节。
	 * <p>
	 * 达到上限时丢弃剩余输出（避免进程缓冲区满导致阻塞），并标记 truncated=true。 字节按
	 * {@link ShellIoUtils#decode(byte[])} 解码为字符串。
	 * </p>
	 */
	private CapturedOutput captureStream(InputStream stream, int maxBytes) {
		try {
			byte[] bytes = stream.readNBytes(maxBytes);
			String text = ShellIoUtils.decode(bytes);
			boolean truncated = false;
			if (bytes.length == maxBytes) {
				// 丢弃剩余输出，避免进程缓冲区满导致阻塞
				long discarded = stream.transferTo(OutputStream.nullOutputStream());
				if (discarded > 0) {
					truncated = true;
				}
			}
			return new CapturedOutput(text, truncated);
		}
		catch (IOException e) {
			return new CapturedOutput("", false);
		}
	}

	/** 安全 join future：被 cancel 时返回空 CapturedOutput，不抛 CancellationException */
	private CapturedOutput safeJoin(CompletableFuture<CapturedOutput> future) {
		try {
			return future.join();
		}
		catch (Exception e) {
			return new CapturedOutput("", false);
		}
	}

	/** Bean 销毁时关闭虚拟线程池,避免资源泄漏 */
	@PreDestroy
	public void destroy() {
		streamIoExecutor.close();
	}

	/**
	 * 格式化成功输出字符串（对齐 opencode modelOutput）。
	 * <p>
	 * 格式：
	 * </p>
	 * <ul>
	 * <li>仅有 stdout：{@code stdout + "\n\nCommand exited with code N."}</li>
	 * <li>仅有 stderr：{@code "stderr:\n" + stderr + "\n\nCommand exited with code N."}</li>
	 * <li>两者都有：{@code stdout + "\n\nstderr:\n" + stderr + "\n\nCommand exited with code N."}</li>
	 * <li>都为空：{@code "Command exited with code N."}</li>
	 * </ul>
	 * 截断标记追加在 stdout/stderr 末尾。最终由 DomainToolCallbackAdapter 截断到 maxOutputLength。
	 */
	private String formatSuccessOutput(ShellOutput output) {
		StringBuilder sb = new StringBuilder();
		if (!output.stdout().isEmpty()) {
			sb.append(output.stdout());
			if (output.stdoutTruncated()) {
				sb.append("\n[stdout capture truncated at the in-memory safety limit]");
			}
		}
		if (!output.stderr().isEmpty()) {
			if (!sb.isEmpty()) {
				sb.append("\n\n");
			}
			sb.append("stderr:\n").append(output.stderr());
			if (output.stderrTruncated()) {
				sb.append("\n[stderr capture truncated at the in-memory safety limit]");
			}
		}
		if (sb.isEmpty()) {
			sb.append("(no output)");
		}
		sb.append("\n\nCommand exited with code ").append(output.exitCode()).append(".");
		return sb.toString();
	}

	/** 格式化超时输出字符串（对齐 opencode 超时文案） */
	private String formatTimeoutOutput(ShellOutput output) {
		StringBuilder sb = new StringBuilder();
		if (!output.stdout().isEmpty()) {
			sb.append(output.stdout());
		}
		if (!output.stderr().isEmpty()) {
			if (!sb.isEmpty()) {
				sb.append("\n\n");
			}
			sb.append("stderr:\n").append(output.stderr());
		}
		sb.append("\n\nCommand timed out before completion.");
		return sb.toString();
	}

	/** 格式化用户取消输出文案（对齐 opencode "User aborted the command" 语义） */
	private String formatCancelledOutput(ShellOutput output) {
		StringBuilder sb = new StringBuilder();
		if (!output.stdout().isEmpty()) {
			sb.append(output.stdout());
		}
		if (!output.stderr().isEmpty()) {
			if (!sb.isEmpty()) {
				sb.append("\n\n");
			}
			sb.append("stderr:\n").append(output.stderr());
		}
		sb.append("\n\n命令已被用户取消（Command cancelled by user）.");
		return sb.toString();
	}

	/**
	 * 解析工作目录（对齐 opencode workdir 解析逻辑）。
	 * <p>
	 * 解析规则：
	 * </p>
	 * <ul>
	 * <li>null/空 → 返回 Session.cwd</li>
	 * <li>相对路径 → Session.cwd.resolve(workdir)</li>
	 * <li>绝对路径 → Path.of(workdir)</li>
	 * </ul>
	 * <p>
	 * 解析后校验是否为目录，非目录返回 null（由调用方返回错误信息）。
	 * </p>
	 * @param workdir LLM 传入的工作目录字符串（可能为 null/空/相对/绝对）
	 * @param sessionCwd Session.cwd，作为相对路径的解析基准
	 * @return 解析后的目录 Path；非目录或解析失败返回 null
	 */
	private Path resolveWorkingDir(String workdir, Path sessionCwd) {
		Path resolved;
		if (workdir == null || workdir.isBlank()) {
			resolved = sessionCwd;
		}
		else {
			Path workdirPath = Path.of(workdir);
			resolved = workdirPath.isAbsolute() ? workdirPath : sessionCwd.resolve(workdirPath);
		}
		return Files.isDirectory(resolved) ? resolved : null;
	}

	/**
	 * 单个输出流的捕获结果。
	 *
	 * @param text 解码后的文本
	 * @param truncated 是否达到 maxOutputBytes 上限被截断
	 */
	private record CapturedOutput(String text, boolean truncated) {
	}

	/**
	 * 把本地执行的 {@link ShellOutcome} 转为统一的 {@link ExecResult}，供 execUnified 的 fallback 返回。
	 * <p>
	 * truncated 字段在转换中丢失（ExecResult 无此字段），与沙箱分支行为一致（沙箱分支 truncated=false）。
	 * </p>
	 */
	private ExecResult toExecResult(ShellOutcome outcome) {
		return new ExecResult(outcome.exitCode(), outcome.stdout(), outcome.stderr(), outcome.timedOut());
	}

	/**
	 * 单次 shell 执行的原始结果（native 本地进程 / 沙箱容器两分支统一出口）。
	 *
	 * @param exitCode 进程退出码（0=成功；超时时为 -1）
	 * @param stdout 标准输出（已解码）
	 * @param stderr 标准错误（已解码）
	 * @param timedOut 是否因超时被截断
	 * @param truncated stdout/stderr 是否因达到 maxOutputBytes 被截断
	 */
	private record ShellOutcome(int exitCode, String stdout, String stderr, boolean timedOut, boolean truncated) {
	}

}
