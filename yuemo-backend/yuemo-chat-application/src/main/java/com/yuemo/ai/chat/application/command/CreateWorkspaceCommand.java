package com.yuemo.ai.chat.application.command;

/**
 * 创建工作区命令（入参）。
 *
 * @param name 工作区名称
 * @param cwd 主工作目录（绝对路径字符串）
 */
public record CreateWorkspaceCommand(String name, String cwd) {

	public CreateWorkspaceCommand {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("工作区名称不能为空");
		}
		if (cwd == null || cwd.isBlank()) {
			throw new IllegalArgumentException("主工作目录不能为空");
		}
	}

}
