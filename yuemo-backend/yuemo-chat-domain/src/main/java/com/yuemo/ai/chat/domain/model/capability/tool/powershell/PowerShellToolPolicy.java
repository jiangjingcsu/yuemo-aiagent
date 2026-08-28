package com.yuemo.ai.chat.domain.model.capability.tool.powershell;

import java.util.List;
import java.util.regex.Pattern;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * PowerShell 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 PowerShell 的领域决策规则：workspace 注入检查、command 非空检查、硬黑名单匹配。 返回
 * {@link PowerShellDecision.ExecuteCommand}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的命令执行 IO
 * 由 infrastructure 层的 {@code PowerShellToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层只做纯逻辑校验（workspace 非空、command 非空、硬黑名单 Pattern 匹配）。 workdir
 * 目录存在性校验（Files.isDirectory，IO）、timeout 上限解析（需读 ToolConfigPort）由 executor 处理， 保持 domain
 * 层纯净与可独立单元测试。
 * </p>
 *
 * <p>
 * <b>硬黑名单</b>（{@link #POWERSHELL_DANGEROUS_PATTERNS}）：不可逆系统级破坏（Remove-Item -Recurse -Force C:\、
 * Format-Volume、Stop-Computer 等），自动拒绝。 可逆但破坏性的操作（git push --force 等）不在本策略处理， 统一由外层
 * {@code ParallelToolCallingManager} 调 {@code PermissionService} 编排， 避免与外层权限决策重复询问用户。
 * </p>
 *
 * <p>
 * 决策流程：
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["decide(tool, req)"] --> B{"workspace != null?"}
 *     B -- 否 --> R1["Reject(缺少工作区上下文)"]
 *     B -- 是 --> C{"command 非空?"}
 *     C -- 否 --> R2["Reject(command 不能为空)"]
 *     C -- 是 --> D{"命中硬黑名单?"}
 *     D -- 是 --> R3["Reject(危险命令被拒绝)"]
 *     D -- 否 --> E["ExecuteCommand(command, workdir, timeout)"]
 * ```
 * @formatter:on
 */
public class PowerShellToolPolicy implements ToolPolicy<PowerShellInput, PowerShellDecision> {

	/**
	 * PowerShell 特有的硬黑名单（不可逆系统级破坏，自动拒绝）。
	 * <p>
	 * 设计要点：
	 * </p>
	 * <ul>
	 * <li>{@code Remove-Item -Recurse -Force C:\}
	 * 覆盖所有别名（{@code rm/del/erase/rd/ri}）与参数顺序可交换、 路径可加引号、
	 * 路径可前置等多种变体，使用零宽正向先行断言（lookahead）确保命令包含 -Recurse + -Force + C:\</li>
	 * <li>关机重启、磁盘清理、执行策略篡改等单独匹配</li>
	 * </ul>
	 * <p>
	 * <b>注意</b>：可逆但破坏性的操作（git push --force / git reset --hard / git clean -fd、
	 * Remove-Item -Recurse -Force &lt;非C路径&gt; 等）不在本策略内部做询问， 统一交给
	 * {@code PermissionService} + permissions.json 规则决策。
	 * </p>
	 */
	private static final List<Pattern> POWERSHELL_DANGEROUS_PATTERNS = List.of(
			// Remove-Item -Recurse -Force C:\ 的所有变体：覆盖别名（Remove-Item|ri|rm|del|erase|rd）+
			// 参数顺序可交换
			// （lookahead -Recurse 与 -Force 出现顺序不限）+ 路径可加引号或前置。
			// Java 字符串中 "\\\\" 表示正则的 "\\"，即匹配一个反斜杠，对应路径分隔符 C:\
			// C:[\\\\/]? 覆盖 C:\ 和 C:/（正斜杠）两种路径分隔符
			Pattern.compile("(?:Remove-Item|ri|rm|del|erase|rd)\\b(?=.*\\b-Recurse\\b)(?=.*\\b-Force\\b)"
					+ "(?=.*C:[\\\\/]?(?:\\s|$|\\*|\"))", Pattern.CASE_INSENSITIVE),
			Pattern.compile("Format-Volume", Pattern.CASE_INSENSITIVE),
			Pattern.compile("Stop-Computer|Restart-Computer", Pattern.CASE_INSENSITIVE),
			Pattern.compile("Clear-Disk|Initialize-Disk", Pattern.CASE_INSENSITIVE),
			Pattern.compile("Set-ExecutionPolicy", Pattern.CASE_INSENSITIVE));

	/**
	 * PowerShell 的权限匹配输入为 command 字符串，供 PermissionRule.matchesPattern 匹配命令模式（如
	 * {@code Remove-Item*}、{@code git push*}）。
	 */
	@Override
	public String extractPermissionInput(PowerShellInput input) {
		return input == null ? null : input.command();
	}

	/**
	 * 领域决策：workspace 注入检查 + command 非空检查 + 硬黑名单匹配。
	 * <p>
	 * 不做任何 IO 操作（不检查 workdir 是否存在、不解析 timeout 上限）。 workdir 目录校验与 timeout 上限解析由 executor
	 * 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 PowerShell 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link PowerShellDecision.ExecuteCommand}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<PowerShellInput> req) {
		PowerShellInput in = req.input();

		// 1. workspace 注入检查（自检场景可能未注入）
		Reject wsReject = requireWorkspace(req);
		if (wsReject != null) {
			return wsReject;
		}

		// 2. command 非空检查（inputschema.json 声明 command 为 required）
		if (in.command() == null || in.command().isBlank()) {
			return new Reject("错误: command 不能为 null 或空白");
		}

		// 3. 硬黑名单检查（不可逆系统级破坏，纯 Pattern 匹配无 IO）
		String command = in.command();
		for (Pattern p : POWERSHELL_DANGEROUS_PATTERNS) {
			if (p.matcher(command).find()) {
				return new Reject("错误: 危险命令被拒绝（命中规则: " + p.pattern() + "）: " + command);
			}
		}

		// 4. workdir 与 timeout 保留原始值，由 executor 做目录存在性校验与配置上限解析
		return new PowerShellDecision.ExecuteCommand(command, in.workdir(), in.timeout());
	}

}
