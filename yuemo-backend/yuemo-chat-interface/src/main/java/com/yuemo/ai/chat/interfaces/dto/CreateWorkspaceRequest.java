package com.yuemo.ai.chat.interfaces.dto;

import com.yuemo.ai.chat.application.command.CreateWorkspaceCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建工作区请求 DTO。
 *
 * @param name 工作区名称（必填）
 * @param cwd 主工作目录（必填，绝对路径字符串）
 */
public record CreateWorkspaceRequest(
		@NotBlank(message = "工作区名称不能为空") @Size(max = 100, message = "工作区名称长度不能超过 100 个字符") String name,
		@NotBlank(message = "主工作目录不能为空") String cwd) {

	/** 转换为应用层命令 */
	public CreateWorkspaceCommand toCommand() {
		return new CreateWorkspaceCommand(name, cwd);
	}

}
