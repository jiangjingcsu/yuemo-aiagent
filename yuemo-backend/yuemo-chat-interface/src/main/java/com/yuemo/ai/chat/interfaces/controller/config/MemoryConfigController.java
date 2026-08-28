package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 记忆模块配置 Controller（memory 段）。
 * <p>
 * 对应前端设置页「记忆」tab 的「记忆配置」折叠面板，管理记忆开关、向量库持久化目录、生命周期阈值等配置
 * （embedding 模型配置已独立到 {@code EmbeddingConfigController} 的 {@code embeddingModels} 段）。
 * PATCH 仅写盘+合并生效，不发事件（lifecycle/maxExtractLength 即时生效，storePath 重启生效）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/memory"] --> B["getSegment(MEMORY) 返回 current().memory()"]
 *     C["PATCH /api/config/memory"] --> D["patchSegment(MEMORY, {enabled: true})"]
 *     D --> E["写盘 + 合并 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/memory")
public class MemoryConfigController {

	private final AdminApplicationService adminService;

	public MemoryConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 memory 段生效值 + memory 段字段元数据 */
	@GetMapping
	public SegmentResponse<ChatSettings.MemorySection> get() {
		return SegmentResponse.of((ChatSettings.MemorySection) adminService.getSegment(ConfigSegment.MEMORY),
				adminService.listSegmentMetadata(ConfigSegment.MEMORY));
	}

	/**
	 * PATCH memory 段字段。
	 * @param patches 相对段根路径，如 {@code {"enabled": true}}（不是 {@code {"memory.enabled":
	 * ...}}），null 值表示删除字段回退 yml 默认
	 * @return 新 memory 段生效值
	 */
	@PatchMapping
	public ChatSettings.MemorySection patch(@RequestBody Map<String, Object> patches) {
		return (ChatSettings.MemorySection) adminService.patchSegment(ConfigSegment.MEMORY, patches);
	}

}
