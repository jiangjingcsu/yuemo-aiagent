package com.yuemo.ai.chat.infrastructure.ai.tool.executor.powershell;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.powershell.PowerShellDecision;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell.AbstractShellExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * PowerShell 命令执行器（Windows 原生，infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link PowerShellDecision.ExecuteCommand}（由
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.powershell.PowerShellToolPolicy} 决策产生），通过 pwsh 或
 * powershell -NoProfile -EncodedCommand 执行命令。公共的 ProcessBuilder/异步读流/超时/编码处理逻辑 由
 * {@link AbstractShellExecutor} 承担，本类提供 shell 命令前缀、Shell 名称与命令预处理（UTF-8 控制台编码前缀 +
 * Base64 编码）。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（进程启动、流捕获、超时控制）与 PowerShell 特有的命令编码， 不含任何领域决策逻辑
 * （参数校验、路径安全、硬黑名单已在 domain 层 Policy 完成）。
 * </p>
 *
 * <p>
 * <b>PowerShell 版本启动期检测</b>：Bean 初始化时（{@link #init()}）检测 {@code pwsh} 是否可用（运行
 * {@code pwsh --version}，配置超时默认 3 秒）； 可用则用 pwsh，不可用则回退 Windows PowerShell 5.1（{@code powershell.exe}）。
 * 检测结果缓存在 {@link #resolvedShellCommand}，{@link #shellCommand()} 退化为纯函数返回该字段， 避免每次调用重复探测且消除首次调用延迟。
 * </p>
 *
 * <p>
 * <b>PowerShell 命令编码与 UTF-8 控制台编码</b>：通过覆盖 {@link #prepareCommand(String)} 将
 * {@code [Console]::OutputEncoding=[Text.Encoding]::UTF8; $OutputEncoding=[Text.Encoding]::UTF8; } 前缀
 * 拼接到原命令前，再整体 Base64(UTF-16LE) 编码，通过 {@code -EncodedCommand} 传给 pwsh/powershell。 双重作用：
 * （1）Base64 编码绕过 Java ProcessBuilder 的 {@code \"} 转义与 PowerShell 引号语法不兼容的问题 （PowerShell
 * 不识别 {@code \"}，导致含双引号的命令引号配对错乱、静默退出无输出）；
 * （2）UTF-8 控制台编码前缀解决 PowerShell 不响应 LANG/LC_ALL 环境变量导致中文输出乱码的问题。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     Init["@PostConstruct init()"] --> P1["detectPwshAvailable(detectTimeoutMs)"]
 *     P1 --> P2["缓存 resolvedShellCommand"]
 *     A["execute(PowerShellDecision, ctx)"] --> B{"switch Decision"}
 *     B -- ExecuteCommand --> C["runShellCommand(command, workdir, timeout, ctx)"]
 *     C --> D["prepareCommand: 长度预检 + UTF-8 前缀 + Base64(UTF-16LE)"]
 *     D --> E["AbstractShellExecutor: ProcessBuilder/异步读流/超时/编码"]
 *     E --> F["返回 ToolExecutionResult(text, ShellOutput)"]
 * ```
 * @formatter:on
 */
@Component
@Slf4j
public class PowerShellToolExecutor extends AbstractShellExecutor<PowerShellDecision> {

	/**
	 * PowerShell UTF-8 控制台编码前缀（注入到每条命令前，再整体 Base64 编码）。
	 * <p>
	 * PowerShell 不响应 LANG/LC_ALL 环境变量，必须显式设置 {@code [Console]::OutputEncoding} 和
	 * {@code $OutputEncoding} 才能让原生 .exe 和 cmdlet 输出 UTF-8。
	 * </p>
	 */
	private static final String UTF8_CONSOLE_PREFIX = "[Console]::OutputEncoding=[Text.Encoding]::UTF8; "
			+ "$OutputEncoding=[Text.Encoding]::UTF8; ";

	/** 工具配置端口（启动期读取 pwsh 探测超时、运行期读取命令长度上限） */
	private final ToolConfigPort toolConfigPort;

	/**
	 * 已解析的 shell 命令前缀（{@link #init()} 启动期检测后写入，不再变更）。
	 * <p>
	 * volatile 保证 {@code @PostConstruct} 写入与后续工具执行线程读取的可见性。 {@code @PostConstruct} 由
	 * Spring 容器在 Bean 初始化阶段单线程调用一次，Bean 完成初始化后才会被注入到其他 Bean 使用， 因此不存在并发写入问题。
	 * </p>
	 */
	private volatile List<String> resolvedShellCommand;

	/**
	 * 构造 PowerShellToolExecutor，注入工具配置端口。
	 * @param toolConfigPort 工具配置端口（提供 pwsh 探测超时与命令长度上限配置，与 Bash 共用 Bash 配置子段）
	 */
	public PowerShellToolExecutor(ToolConfigPort toolConfigPort) {
		this.toolConfigPort = toolConfigPort;
	}

	/**
	 * Bean 初始化时探测 pwsh 可用性，结果缓存到 {@link #resolvedShellCommand}。
	 * <p>
	 * 由 Spring 容器在 Bean 注入完成后单线程调用一次。{@link #shellCommand()} 退化为纯函数返回该字段， 消除首次调用延迟。 探测超时从
	 * {@link ToolConfigPort.Bash.PowerShell#detectTimeoutMs()} 读取（默认 3000ms）。
	 * </p>
	 */
	@PostConstruct
	void init() {
		long detectTimeoutMs = toolConfigPort.bash().powershell().detectTimeoutMs();
		boolean pwshAvailable = detectPwshAvailable(detectTimeoutMs);
		resolvedShellCommand = pwshAvailable ? List.of("pwsh", "-NoProfile", "-EncodedCommand")
				: List.of("powershell", "-NoProfile", "-EncodedCommand");
		log.info("[POWERSHELL] 检测到 shell: {}", resolvedShellCommand.getFirst());
	}

	@Override
	public ToolType supportType() {
		return ToolType.POWER_SHELL;
	}

	/**
	 * 执行 PowerShell 命令决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link PowerShellDecision} 的唯一 sealed 子类型
	 * {@link PowerShellDecision.ExecuteCommand}， 提取 command/workdir/timeout 后委托给
	 * {@link AbstractShellExecutor#runShellCommand} 执行。
	 * </p>
	 * @param decision 领域决策（携带 command/workdir/timeout）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(PowerShellDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case PowerShellDecision.ExecuteCommand c -> runShellCommand(c.command(), c.workdir(), c.timeout(), ctx);
		};
	}

	@Override
	protected List<String> shellCommand() {
		return resolvedShellCommand;
	}

	@Override
	protected String shellName() {
		return "powershell";
	}

	/**
	 * 命令预处理：长度预检 + UTF-8 控制台编码前缀拼接 + Base64(UTF-16LE) 编码。
	 * <p>
	 * 超长命令预检：避免 Base64 编码后超出 PowerShell -EncodedCommand 长度限制或占用过多内存， 上限从
	 * {@link ToolConfigPort.Bash.PowerShell#maxCommandLength()} 读取（默认 1000000 字符）。
	 * </p>
	 * <p>
	 * 拼接 UTF-8 控制台编码前缀后整体 Base64(UTF-16LE) 编码： -EncodedCommand 要求 Base64(UTF-16LE) 输入，
	 * PowerShell 解码后得到原始命令字符串。 Base64 只含 [A-Za-z0-9+/=]，不含空格/引号/反斜杠，Java ProcessBuilder
	 * 不会加引号转义， 彻底绕过 \" 转义与 PowerShell 引号语法不兼容导致引号配对错乱、静默退出无输出的问题。
	 * </p>
	 * @param command 原始命令字符串
	 * @return Base64(UTF-16LE) 编码后的命令字符串
	 * @throws IllegalArgumentException 命令长度超过 maxCommandLength 上限时抛出
	 */
	@Override
	protected String prepareCommand(String command) {
		int maxLen = toolConfigPort.bash().powershell().maxCommandLength();
		if (command.length() > maxLen) {
			throw new IllegalArgumentException("命令过长（" + command.length() + " 字符），超过上限 " + maxLen + " 字符，拒绝执行");
		}
		String fullCommand = UTF8_CONSOLE_PREFIX + command;
		return Base64.getEncoder().encodeToString(fullCommand.getBytes(StandardCharsets.UTF_16LE));
	}

	/**
	 * 探测 pwsh 是否可用。
	 * <p>
	 * 运行 {@code pwsh -NoProfile -Command "$PSVersionTable.PSVersion.ToString()"}，指定毫秒内退出码
	 * 0 视为可用。 任何异常 （IOException/InterruptedException/超时/非 0 退出码）视为不可用，回退 powershell。
	 * </p>
	 * @param detectTimeoutMs 探测超时（毫秒）
	 * @return true=pwsh 可用，false=不可用回退 powershell
	 */
	private boolean detectPwshAvailable(long detectTimeoutMs) {
		Process process = null;
		try {
			process = new ProcessBuilder("pwsh", "-NoProfile", "-Command", "$PSVersionTable.PSVersion.ToString()")
				.start();
			boolean finished = process.waitFor(detectTimeoutMs, TimeUnit.MILLISECONDS);
			if (!finished) {
				log.warn("[POWERSHELL] pwsh 探测超时（{}ms），回退 powershell", detectTimeoutMs);
				return false;
			}
			boolean available = process.exitValue() == 0;
			if (!available) {
				log.warn("[POWERSHELL] pwsh 探测退出码非 0: {}，回退 powershell", process.exitValue());
			}
			return available;
		}
		catch (Exception e) {
			log.warn("[POWERSHELL] pwsh 探测失败，回退 powershell: {}", e.getMessage());
			return false;
		}
		finally {
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
			}
		}
	}

}
