package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.port.sandbox.SandboxStatusPort.SandboxStatus;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 沙箱状态 Controller（无副作用只读）。
 * <p>
 * 暴露沙箱的「开关状态 + Docker 可达性」，供设置页/状态栏展示启动探测结果。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/sandbox/status"] --> B["adminService.sandboxStatus()"]
 *     B --> C["SandboxContainerManager.status() 读 config + 启动探测结果"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/sandbox")
public class SandboxController {

	private final AdminApplicationService adminService;

	public SandboxController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 沙箱可用性状态：{enabled, available, message?, checkedAt?} */
	@GetMapping("/status")
	public SandboxStatus status() {
		return adminService.sandboxStatus();
	}

}