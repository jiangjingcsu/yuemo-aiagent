package com.yuemo.ai.chat.domain.model.capability.tool.powershell;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * PowerShell 工具决策（sealed interface，携带执行器所需的结构化参数）。
 * <p>
 * 由 {@link PowerShellToolPolicy#decide} 在领域校验通过后返回，{@code PowerShellToolExecutor} 通过
 * {@code switch} 穷尽匹配唯一决策类型 {@link ExecuteCommand}，执行命令。
 * </p>
 *
 * <p>
 * <b>sealed 设计</b>：permits 固定子类型 {@link ExecuteCommand}。PowerShell 工具只有"执行命令"一种决策路径，
 * sealed 带来编译期穷尽检查，未来若新增分支只需扩展 permits 列表。
 * </p>
 *
 * <p>
 * <b>自包含契约</b>：{@link ExecuteCommand} 携带 {@code command}/{@code workdir}/{@code timeout}
 * 三个原始值， 执行器无需回溯 {@code ToolCallRequest}。{@code workdir} 与 {@code timeout} 保留原始字符串/包装类型，
 * 由执行器做目录存在性（IO）与配置上限解析（需读 ToolConfigPort）。
 * </p>
 */
public sealed interface PowerShellDecision extends Decision permits PowerShellDecision.ExecuteCommand {

	/**
	 * 执行 PowerShell 命令决策。
	 *
	 * @param command 要执行的 PowerShell 命令（非空，已通过硬黑名单检查）
	 * @param workdir 可选工作目录字符串（null/空表示用 Session.cwd；相对路径从 Session.cwd 解析；绝对路径直接使用）
	 * @param timeout 可选超时毫秒数（null/0 表示用默认值；上限由 {@code yuemo.tools.bash.max-timeout} 配置截断）
	 */
	record ExecuteCommand(String command, String workdir, Long timeout) implements PowerShellDecision {

		/**
		 * Compact 构造器：校验 command 非空。
		 * @throws IllegalArgumentException command 为 null 或空白时抛出
		 */
		public ExecuteCommand {
			if (command == null || command.isBlank()) {
				throw new IllegalArgumentException("command 不能为 null 或空白");
			}
		}

	}

}
