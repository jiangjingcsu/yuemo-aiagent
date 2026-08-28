package com.yuemo.ai.chat.infrastructure.ai.skill;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.infrastructure.sandbox.DockerSandboxService.ExecResult;
import com.yuemo.ai.chat.infrastructure.sandbox.SandboxContainerManager;
import com.yuemo.ai.chat.infrastructure.util.ShellIoUtils;
import com.yuemo.ai.chat.infrastructure.util.SystemUtils;
import lombok.extern.slf4j.Slf4j;

/**
 * Skill 内嵌 shell 命令执行器。
 * <p>
 * 对齐 Claude Code 的 {@code promptShellExecution} 逻辑：在 SkillTool 加载 SKILL.md 并完成参数替换后，扫描内嵌
 * shell 语法，执行命令并将输出替换回原文，使 LLM 看到的是命令执行结果而非原始命令。
 * </p>
 *
 * <p>
 * <b>支持的两种语法</b>：
 * <ul>
 * <li>代码块语法：{@code ```!command```}（三个反引号+感叹号开头，三个反引号结尾）</li>
 * <li>行内语法：{@code !`command`}（感叹号+反引号包裹命令）</li>
 * </ul>
 *
 * <p>
 * <b>沙箱隔离</b>：与 Bash/PowerShell 一致，受 {@code tools.sandbox.enabled} 控制。开启时委托
 * {@link SandboxContainerManager} 在 Docker 容器内执行（以宿主机 workspace cwd 为容器复用 key）；
 * 关闭时走本地进程分支。输出解码统一复用 {@link ShellIoUtils}（与 AbstractShellExecutor 行为一致）。
 * </p>
 *
 * <p>
 * <b>失败处理</b>：命令执行失败（exit code 非 0、超时、异常）时，将命令块替换为错误信息，继续处理后续命令 （Skill 内嵌 shell
 * 的语义是"尽力替换"，不影响后续命令块）。
 * </p>
 *
 * <p>
 * <b>工作目录</b>：由调用方传入（宿主机工作目录 + 宿主机 workspace cwd）。内置 skill 无真实目录时工作目录回退到 session.cwd。
 * </p>
 *
 * <p>
 * <b>超时配置</b>：从 {@code tools.skill.timeoutSeconds}
 * 读取（{@link ToolConfigPort.Skill#timeoutSeconds()} ），默认 30 秒，支持运行时 PATCH
 * 热更新。沙箱分支按毫秒换算后传给容器 exec。
 * </p>
 */
@Component
@Slf4j
public class SkillShellExecutor {

	/** 代码块语法：```!command``` */
	private static final Pattern CODE_BLOCK_PATTERN = Pattern.compile("```!\\s*\\n([\\s\\S]*?)```");

	/** 行内语法：!`command` */
	private static final Pattern INLINE_PATTERN = Pattern.compile("!`([^`]+)`");

	private final ToolConfigPort toolConfigPort;

	/** 沙箱容器管理器（Spring 注入，懒连接 Docker，不依赖沙箱是否开启）。 */
	@Autowired
	private SandboxContainerManager sandboxContainerManager;

	/**
	 * 本地分支输出读取专用命名虚拟线程池。
	 * <p>
	 * 子进程 {@code readAllBytes} 是阻塞 IO，用命名虚拟线程池执行，避免占用 ForkJoinPool.commonPool
	 * 导致其他并行任务饥饿（对齐 AbstractShellExecutor 惯例）。
	 * </p>
	 */
	private final ExecutorService streamIoExecutor = Executors
		.newThreadPerTaskExecutor(Thread.ofVirtual().name("skill-shell-io-", 0).factory());

	/**
	 * 构造执行器。
	 * @param toolConfigPort 工具配置端口，读取 {@code tools.skill.timeoutSeconds} 与
	 * {@code tools.sandbox} 配置
	 */
	public SkillShellExecutor(ToolConfigPort toolConfigPort) {
		this.toolConfigPort = toolConfigPort;
	}

	/**
	 * 扫描内容中的内嵌 shell 语法，执行命令并将输出替换回原文。
	 * @param content SKILL.md 内容（已完成参数替换）
	 * @param workspaceRoot 宿主机 workspace cwd（沙箱容器复用 key 与路径翻译基准；沙箱关闭时忽略）
	 * @param workingDir 命令执行的工作目录（skill 所在目录或 session.cwd）
	 * @return 替换后的内容（命令块已被执行输出替换）
	 */
	public String renderEmbeddedShell(String content, Path workspaceRoot, Path workingDir) {
		if (content == null || content.isEmpty()) {
			return content;
		}

		// 1. 处理代码块语法：```!command```
		String result = replacePattern(content, CODE_BLOCK_PATTERN, workspaceRoot, workingDir);

		// 2. 处理行内语法：!`command`
		result = replacePattern(result, INLINE_PATTERN, workspaceRoot, workingDir);

		return result;
	}

	/**
	 * 用指定正则扫描内容，对每个匹配的命令块执行命令并替换为输出。
	 */
	private String replacePattern(String content, Pattern pattern, Path workspaceRoot, Path workingDir) {
		Matcher matcher = pattern.matcher(content);
		StringBuilder sb = new StringBuilder();
		while (matcher.find()) {
			String command = matcher.group(1).trim();
			String output = executeCommand(command, workspaceRoot, workingDir);
			matcher.appendReplacement(sb, Matcher.quoteReplacement(output));
		}
		matcher.appendTail(sb);
		return sb.toString();
	}

	/**
	 * 执行单条 shell 命令，返回输出文本。
	 * <p>
	 * 失败时返回错误信息字符串（不抛异常），保证后续命令能继续处理。enabled 判断下沉到
	 * {@link SandboxContainerManager#execUnified}，本方法只调统一入口并传入本地执行 fallback。
	 * </p>
	 */
	private String executeCommand(String command, Path workspaceRoot, Path workingDir) {
		if (command.isEmpty()) {
			return "";
		}
		log.debug("[SKILL-SHELL] 执行命令: {} (cwd={})", command, workingDir);
		try {
			long timeoutMs = toolConfigPort.skill().timeoutSeconds() * 1000L;
			ExecResult execResult = sandboxContainerManager.execUnified(workspaceRoot, workingDir, command, timeoutMs,
					(workdir, cmd, timeout) -> executeNativeAsExecResult(cmd, workdir, timeout));
			return formatExecResult(command, execResult);
		}
		catch (BusinessException e) {
			log.error("[SKILL-SHELL] 沙箱不可用: cmd={}", command, e);
			return "[沙箱不可用: " + e.getMessage() + "]";
		}
		catch (Exception e) {
			log.error("[SKILL-SHELL] 命令执行异常: cmd={}", command, e);
			return "[命令执行异常: " + e.getMessage() + "]";
		}
	}

	/**
	 * 把 {@link ExecResult} 格式化为输出文本（合并 stdout/stderr，处理超时/失败）。
	 * <p>
	 * 沙箱分支与本地分支统一使用本方法格式化结果，替代原 executeInSandbox/executeNative 各自的格式化逻辑。
	 * </p>
	 * @param command 原始命令（用于错误信息）
	 * @param execResult 统一执行结果
	 * @return 输出文本（非 0 退出码/超时也返回原始输出，由上层错误信息包装）
	 */
	private String formatExecResult(String command, ExecResult execResult) {
		if (execResult.timedOut()) {
			return "[命令超时: " + command + "]";
		}
		String output = execResult.stdout().trim();
		if (execResult.stderr() != null && !execResult.stderr().isBlank()) {
			String stderr = execResult.stderr().trim();
			output = output.isEmpty() ? stderr : output + "\n" + stderr;
		}
		if (execResult.exitCode() != 0) {
			log.warn("[SKILL-SHELL] 命令失败: exit={} cmd={}", execResult.exitCode(), command);
			return "[命令失败: exit code=" + execResult.exitCode() + "\n" + output + "]";
		}
		return output;
	}

	/**
	 * 本地分支：用 ProcessBuilder 启动子进程，异步读输出，解码复用 {@link ShellIoUtils}。
	 * <p>
	 * 保持 {@code redirectErrorStream(true)} 合并 stdout/stderr（原 executeNative 行为）， 合并输出放到
	 * {@link ExecResult#stdout()}，stderr 留空。formatExecResult 处理 stderr 时为空不影响输出。
	 * </p>
	 * @return 统一执行结果（与沙箱分支返回类型一致）
	 */
	private ExecResult executeNativeAsExecResult(String command, Path workingDir, long timeoutMs) {
		ProcessBuilder pb = buildProcessBuilder(command, workingDir);
		pb.redirectErrorStream(true);
		try {
			Process process = pb.start();
			// 异步读取输出，避免 readAllBytes 阻塞导致子进程输出填满管道缓冲区后死锁
			var inputStream = process.getInputStream();
			CompletableFuture<byte[]> outputFuture = CompletableFuture.supplyAsync(() -> {
				try {
					return inputStream.readAllBytes();
				}
				catch (IOException e) {
					return new byte[0];
				}
			}, streamIoExecutor);
			boolean finished;
			try {
				finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				finished = false;
			}
			if (!finished) {
				process.destroyForcibly();
				outputFuture.cancel(true);
				log.warn("[SKILL-SHELL] 命令超时: {}", command);
				return new ExecResult(-1, "", "", true);
			}
			String output = ShellIoUtils.decode(outputFuture.join());
			int exitCode = process.exitValue();
			return new ExecResult(exitCode, output, "", false);
		}
		catch (IOException e) {
			throw new IllegalStateException("启动 shell 失败: " + e.getMessage(), e);
		}
	}

	/**
	 * 根据操作系统构建 ProcessBuilder。
	 * <p>
	 * Windows 用 cmd.exe /c，其他系统用 sh -c，以支持管道、重定向等 shell 语法。
	 * </p>
	 */
	private ProcessBuilder buildProcessBuilder(String command, Path workingDir) {
		ProcessBuilder pb;
		if (SystemUtils.isWindows()) {
			pb = new ProcessBuilder("cmd.exe", "/c", command);
		}
		else {
			pb = new ProcessBuilder("sh", "-c", command);
		}
		if (workingDir != null) {
			pb.directory(workingDir.toFile());
		}
		return pb;
	}

	/** Bean 销毁时关闭命名虚拟线程池，避免资源泄漏（对齐 AbstractShellExecutor）。 */
	@PreDestroy
	public void destroy() {
		streamIoExecutor.close();
	}

}