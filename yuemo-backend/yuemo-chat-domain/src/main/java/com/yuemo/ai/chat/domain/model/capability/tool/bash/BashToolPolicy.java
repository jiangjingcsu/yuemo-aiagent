package com.yuemo.ai.chat.domain.model.capability.tool.bash;

import java.util.List;
import java.util.regex.Pattern;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * Bash 工具决策策略（分离决策逻辑与聚合根状态，决策规则不依赖 Tool 实例字段）。
 * <p>
 * 封装 Bash 的领域决策规则：workspace 注入检查、command 非空检查、硬黑名单匹配。 返回
 * {@link BashDecision.ExecuteCommand}（携带执行参数）或 {@link Reject}（携带拒绝原因）。 真正的命令执行 IO
 * 由 infrastructure 层的 {@code BashToolExecutor} 执行。
 * </p>
 *
 * <p>
 * <b>职责边界</b>：决策层只做纯逻辑校验（workspace 非空、command 非空、硬黑名单 Pattern 匹配）。 workdir
 * 目录存在性校验（Files.isDirectory，IO）、timeout 上限解析（需读 ToolConfigPort）由 executor 处理， 保持 domain
 * 层纯净与可独立单元测试。
 * </p>
 *
 * <p>
 * <b>硬黑名单</b>（{@link #BASH_DANGEROUS_PATTERNS}）：不可逆系统级破坏（rm -rf /、mkfs 等）， 自动拒绝。 可逆但破坏性的操作
 * （git push --force、rm -rf &lt;path&gt; 等）不在本策略处理， 统一由外层 {@code ParallelToolCallingManager} 调
 * {@code PermissionService} 编排（PermissionMode 状态机 + permissions.json 规则匹配 + PermissionAskPort 询问），
 * 避免与外层权限决策重复询问用户。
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
public class BashToolPolicy implements ToolPolicy<BashInput, BashDecision> {

	/**
	 * Bash 特有的硬黑名单（不可逆系统级破坏，自动拒绝）。
	 * <p>
	 * 设计要点：
	 * </p>
	 * <ul>
	 * <li>{@code rm -rf /}、{@code rm -rf ~}、{@code rm -rf $HOME} 后允许空格/行尾/星号，或尾随斜杠后紧跟
	 * 空格/行尾/星号（堵住 {@code rm -rf ~/} 加尾斜杠绕过家目录保护的漏洞）</li>
	 * <li>{@code format}、{@code shutdown}、{@code reboot}、{@code halt}、{@code poweroff}、{@code mkfs}
	 * 采用 命令位置匹配（{@code ^} 或 {@code ;|&} 后）+ 可选 {@code sudo} 前缀，避免误判
	 * {@code echo "shutdown scheduled"}、{@code grep reboot README.md}、{@code cat mkfs-notes.md}
	 * 等合法命令</li>
	 * <li>fork bomb、直接写设备等单独匹配</li>
	 * </ul>
	 * <p>
	 * <b>注意</b>：可逆但破坏性的操作（git push --force / git reset --hard / git clean -fd、
	 * {@code rm -rf <非系统路径>} 等）不在本策略内部做询问， 统一交给 {@code PermissionService} +
	 * permissions.json 规则决策。
	 * </p>
	 */
	private static final List<Pattern> BASH_DANGEROUS_PATTERNS = List.of(
			// rm -rf /：根目录递归删除（/ 后必须空格/行尾/星号，避免误杀 rm -rf /home/user/tmp）
			Pattern.compile("rm\\s+-rf\\s+/(?:\\s|$|\\*)"),
			// rm -rf ~：家目录递归删除（~ 后允许空格/行尾，或尾随斜杠后紧跟空格/行尾/星号——堵住 rm -rf ~/ 绕过）
			Pattern.compile("rm\\s+-rf\\s+~(?:/(?:\\s|$|\\*)|\\s|$)"),
			// rm -rf $HOME：家目录递归删除（环境变量形式，$HOME 后允许空格/行尾或尾随斜杠后空格/行尾/星号）
			Pattern.compile("rm\\s+-rf\\s+\\$HOME(?:/(?:\\s|$|\\*)|\\s|$)"),
			// format / shutdown / reboot / halt / poweroff / mkfs：命令位置匹配（^ 或 ;|& 后）+ 可选
			// sudo 前缀，
			// 避免误判 echo "shutdown scheduled"、grep reboot README.md、cat mkfs-notes.md
			// 等合法命令
			Pattern.compile("(?:^|[;|&]\\s*)(?:sudo\\s+)?(?:format|shutdown|reboot|halt|poweroff|mkfs)\\b"),
			Pattern.compile("dd\\s+.*of=/dev/"), Pattern.compile(":\\(\\)\\s*\\{\\s*:"),
			// 限制为块设备（/dev/sd[a-z]+），原 >/dev/sd 匹配过宽会误杀 >/dev/sda1.txt 等普通文件路径
			Pattern.compile(">\\s*/dev/sd[a-z]+(?:\\s|$)"));

	/**
	 * Bash 的权限匹配输入为 command 字符串，供 PermissionRule.matchesPattern 匹配命令模式（如
	 * {@code rm *}、{@code git push*}）。
	 */
	@Override
	public String extractPermissionInput(BashInput input) {
		return input == null ? null : input.command();
	}

	/**
	 * 领域决策：workspace 注入检查 + command 非空检查 + 硬黑名单匹配。
	 * <p>
	 * 不做任何 IO 操作（不检查 workdir 是否存在、不解析 timeout 上限）。 workdir 目录校验与 timeout 上限解析由 executor
	 * 处理。
	 * </p>
	 * @param tool 工具聚合根（当前 Bash 决策不读 tool 状态，保留参数为接口契约）
	 * @param req 强类型工具调用请求
	 * @return {@link BashDecision.ExecuteCommand}（允许执行）或 {@link Reject}（拒绝执行）
	 */
	@Override
	public Decision decide(Tool tool, ToolCallRequest<BashInput> req) {
		BashInput in = req.input();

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
		for (Pattern p : BASH_DANGEROUS_PATTERNS) {
			if (p.matcher(command).find()) {
				return new Reject("错误: 危险命令被拒绝（命中规则: " + p.pattern() + "）: " + command);
			}
		}

		// 4. workdir 与 timeout 保留原始值，由 executor 做目录存在性校验与配置上限解析
		return new BashDecision.ExecuteCommand(command, in.workdir(), in.timeout());
	}

}
