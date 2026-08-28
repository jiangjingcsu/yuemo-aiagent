package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.McpSection;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * MCP 业务配置 Controller（mcp 段）。
 * <p>
 * 对应前端设置页「MCP」tab，管理 enabled/defaultTimeoutMs/defaultInitTimeoutMs/oauth 等子段。
 * PATCH 后通过 {@code McpConfigChangedEvent} 触发副作用：{@code enabled} 真正变化时调
 * {@code YuemoMcpClientManager.reload()} 重连/断开所有 MCP server。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/mcp"] --> B["getSegment(MCP) 返回 McpSection"]
 *     C["PATCH /api/config/mcp"] --> D["patchSegment(MCP, {enabled: false})"]
 *     D --> E["写盘 + 合并 + 发布 McpConfigChangedEvent"]
 *     E --> F["McpConfigChangedListener → mcpClientManager.reload"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/mcp")
public class McpConfigController {

	private final AdminApplicationService adminService;

	public McpConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 mcp 段生效值 + mcp 段字段元数据 */
	@GetMapping
	public SegmentResponse<McpSection> get() {
		return SegmentResponse.of((McpSection) adminService.getSegment(ConfigSegment.MCP),
				adminService.listSegmentMetadata(ConfigSegment.MCP));
	}

	/**
	 * PATCH mcp 段字段。
	 * @param patches 相对段根路径，如 {@code {"enabled": false}}，null 值表示删除字段回退 yml 默认
	 * @return 新 mcp 段生效值
	 */
	@PatchMapping
	public McpSection patch(@RequestBody Map<String, Object> patches) {
		return (McpSection) adminService.patchSegment(ConfigSegment.MCP, patches);
	}

}
