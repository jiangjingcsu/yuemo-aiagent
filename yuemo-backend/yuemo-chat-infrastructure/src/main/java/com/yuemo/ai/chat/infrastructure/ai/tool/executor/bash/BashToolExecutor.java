package com.yuemo.ai.chat.infrastructure.ai.tool.executor.bash;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.bash.BashDecision;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.shell.AbstractShellExecutor;

/**
 * Bash 命令执行器（infrastructure 层，负责 IO 执行）。
 * <p>
 * 消费 {@link BashDecision.ExecuteCommand}（由 {@link com.yuemo.ai.chat.domain.model.capability.tool.bash.BashToolPolicy}
 * 决策产生），通过 {@code bash -c} 启动子进程执行命令。公共的 ProcessBuilder/异步读流/超时/编码处理逻辑 由
 * {@link AbstractShellExecutor} 承担，本类仅提供 shell 命令前缀与 Shell 名称。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：本类仅做 IO 操作（进程启动、流捕获、超时控制），不含任何领域决策逻辑 （参数校验、路径安全、硬黑名单已在
 * domain 层 Policy 完成）。
 * </p>
 *
 * <p>
 * <b>bash 可用性</b>：本类不在启动期探测 bash 是否可用。 Windows 中文系统上 PATH 中的 {@code bash} 常解析到
 * {@code C:\Users\<user>\AppData\Local\Microsoft\WindowsApps\bash.exe}（WSL 入口的 App Execution Alias
 * stub），WSL 未安装时调用会输出 UTF-16 LE 编码的中文错误消息并退出码 1。 bash 可用性探测由
 * {@code EnvironmentSectionProvider} 在 Windows 系统下执行， 结果通过 system prompt 告知 LLM；本工具调用时若 bash 不可用，
 * 输出乱码由 {@link AbstractShellExecutor} 的无 BOM UTF-16 LE/BE 启发式检测兜底正确解码。
 * </p>
 *
 * <p>
 * 执行流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["execute(BashDecision, ctx)"] --> B{"switch Decision"}
 *     B -- ExecuteCommand --> C["runShellCommand(command, workdir, timeout, ctx)"]
 *     C --> D["AbstractShellExecutor 处理: workdir/timeout/ProcessBuilder/异步读流/超时/编码"]
 *     D --> E["返回 ToolExecutionResult(text, ShellOutput)"]
 * ```
 * @formatter:on
 */
@Component
public class BashToolExecutor extends AbstractShellExecutor<BashDecision> {

	@Override
	public ToolType supportType() {
		return ToolType.BASH;
	}

	/**
	 * 执行 Bash 命令决策（IO 操作）。
	 * <p>
	 * 通过 {@code switch} 穷尽匹配 {@link BashDecision} 的唯一 sealed 子类型
	 * {@link BashDecision.ExecuteCommand}， 提取 command/workdir/timeout 后委托给
	 * {@link AbstractShellExecutor#runShellCommand} 执行。
	 * </p>
	 * @param decision 领域决策（携带 command/workdir/timeout）
	 * @param ctx 执行上下文（携带配置端口、原始 request）
	 * @return 执行结果（text 给 LLM，structured 给前端）
	 */
	@Override
	public ToolExecutionResult execute(BashDecision decision, ToolExecutionContext ctx) {
		return switch (decision) {
			case BashDecision.ExecuteCommand c -> runShellCommand(c.command(), c.workdir(), c.timeout(), ctx);
		};
	}

	@Override
	protected List<String> shellCommand() {
		return List.of("bash", "-c");
	}

	@Override
	protected String shellName() {
		return "bash";
	}

}
