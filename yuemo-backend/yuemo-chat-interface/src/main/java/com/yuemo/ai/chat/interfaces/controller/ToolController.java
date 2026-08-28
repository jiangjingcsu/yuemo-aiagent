package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.interfaces.dto.ToolDetailResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工具查询控制器。
 * <p>
 * 提供已注册工具详情查询接口（仅内置，无 workspace 维度）：
 * </p>
 * <ul>
 * <li>{@code GET /api/tools/details} - 返回工具名 + 描述 + scope（用于设置页展示）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/tools")
public class ToolController {

	private final AdminApplicationService adminApplicationService;

	public ToolController(AdminApplicationService adminApplicationService) {
		this.adminApplicationService = adminApplicationService;
	}

	/** 获取所有已注册工具的详情（名称 + 描述 + scope） */
	@GetMapping("/details")
	public ToolDetailResponse listDetails() {
		return ToolDetailResponse.from(adminApplicationService.listToolDescriptions());
	}

}
