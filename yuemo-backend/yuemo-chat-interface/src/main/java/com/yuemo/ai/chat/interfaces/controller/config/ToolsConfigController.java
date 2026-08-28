package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ToolsSection;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工具业务配置 Controller（tools 段）。
 * <p>
 * 对应前端设置页「工具」tab，管理 bash/read/subagent/web/common/fileEdit/fileWrite/workflow/skill/report 等子段。
 * 无副作用，PATCH 仅写盘+合并生效，不发事件。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/tools"] --> B["getSegment(TOOLS) 返回 ToolsSection"]
 *     C["PATCH /api/config/tools"] --> D["patchSegment(TOOLS, {bash.timeoutSeconds: 30})"]
 *     D --> E["写盘 + 合并 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/tools")
public class ToolsConfigController {

	private final AdminApplicationService adminService;

	public ToolsConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 tools 段生效值 + tools 段字段元数据 */
	@GetMapping
	public SegmentResponse<ToolsSection> get() {
		return SegmentResponse.of((ToolsSection) adminService.getSegment(ConfigSegment.TOOLS),
				adminService.listSegmentMetadata(ConfigSegment.TOOLS));
	}

	/**
	 * PATCH tools 段字段。
	 * @param patches 相对段根路径，如 {@code {"bash.timeoutSeconds": 30}}，null 值表示删除字段回退 yml 默认
	 * @return 新 tools 段生效值
	 */
	@PatchMapping
	public ToolsSection patch(@RequestBody Map<String, Object> patches) {
		return (ToolsSection) adminService.patchSegment(ConfigSegment.TOOLS, patches);
	}

}
