package com.yuemo.ai.chat.interfaces.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.yuemo.ai.chat.interfaces.dto.CommandResponse;

/**
 * Command 查询控制器。
 * <p>
 * 提供用户面向的会话操作命令列表查询接口（如 {@code /help}）。命令为内置枚举，不分级、无配置文件， source 固定为
 * {@code embedded}。前端输入框 slash 菜单通过此接口列出可用命令。
 * </p>
 */
@RestController
@RequestMapping("/api/commands")
public class CommandController {

	/**
	 * 获取所有已注册命令。
	 */
	@GetMapping
	public CommandResponse list() {
		return CommandResponse.fromAll();
	}

}
