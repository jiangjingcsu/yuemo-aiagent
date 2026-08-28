package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工作区配置 Controller（trustedWorkspaces 段）。
 * <p>
 * 对应前端设置页「工作区」tab，管理已信任的目录路径列表。 无副作用，PATCH 仅写盘+生效，不发事件。无标量字段元数据（整体替换语义）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/workspaces"] --> B["getSegment(WORKSPACES) 返回 List<String>"]
 *     C["PATCH /api/config/workspaces"] --> D["patchSegment(WORKSPACES, {trustedWorkspaces: [...]})"]
 *     D --> E["写盘 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/workspaces")
public class WorkspaceConfigController {

	private final AdminApplicationService adminService;

	public WorkspaceConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 trustedWorkspaces 列表（无元数据，metadata 为空列表） */
	@GetMapping
	public SegmentResponse<List<String>> get() {
		@SuppressWarnings("unchecked")
		List<String> workspaces = (List<String>) adminService.getSegment(ConfigSegment.WORKSPACES);
		return SegmentResponse.of(workspaces, adminService.listSegmentMetadata(ConfigSegment.WORKSPACES));
	}

	/**
	 * PATCH trustedWorkspaces 字段（整体替换语义）。
	 * @param patches 相对段根路径，如 {@code {"trustedWorkspaces": ["/path/a", "/path/b"]}}
	 * @return 新 trustedWorkspaces 列表
	 */
	@PatchMapping
	public List<String> patch(@RequestBody Map<String, Object> patches) {
		@SuppressWarnings("unchecked")
		List<String> result = (List<String>) adminService.patchSegment(ConfigSegment.WORKSPACES, patches);
		return result;
	}

}
