package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.AgentsSection;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Agent 全局配置 Controller（agents 段）。
 * <p>
 * 对应前端设置页「Agents」tab，管理 {@code defaultMaxSteps} 等全局 Agent 参数。
 * 无副作用，PATCH 仅写盘+合并生效，不发事件。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/agents"] --> B["getSegment(AGENTS) 返回 AgentsSection"]
 *     C["PATCH /api/config/agents"] --> D["patchSegment(AGENTS, {defaultMaxSteps: 50})"]
 *     D --> E["写盘 + 合并 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/agents")
public class AgentsConfigController {

	private final AdminApplicationService adminService;

	public AgentsConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 agents 段生效值 + agents 段字段元数据 */
	@GetMapping
	public SegmentResponse<AgentsSection> get() {
		return SegmentResponse.of((AgentsSection) adminService.getSegment(ConfigSegment.AGENTS),
				adminService.listSegmentMetadata(ConfigSegment.AGENTS));
	}

	/**
	 * PATCH agents 段字段。
	 * @param patches 相对段根路径，如 {@code {"defaultMaxSteps": 50}}，null 值表示删除字段回退 yml 默认
	 * @return 新 agents 段生效值
	 */
	@PatchMapping
	public AgentsSection patch(@RequestBody Map<String, Object> patches) {
		return (AgentsSection) adminService.patchSegment(ConfigSegment.AGENTS, patches);
	}

}
