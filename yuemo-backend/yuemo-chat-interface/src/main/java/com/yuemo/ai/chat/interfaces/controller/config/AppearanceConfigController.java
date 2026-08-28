package com.yuemo.ai.chat.interfaces.controller.config;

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
 * 外观配置 Controller（theme 段，单字段）。
 * <p>
 * 对应前端设置页「外观」tab，仅管理 {@code theme}（system/light/dark）。 无副作用，PATCH 仅写盘+生效，不发事件。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/appearance"] --> B["getSegment(APPEARANCE) 返回 theme"]
 *     C["PATCH /api/config/appearance"] --> D["patchSegment(APPEARANCE, {theme: 'dark'})"]
 *     D --> E["写盘 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/appearance")
public class AppearanceConfigController {

	private final AdminApplicationService adminService;

	public AppearanceConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 theme 值 + appearance 段字段元数据 */
	@GetMapping
	public SegmentResponse<String> get() {
		return SegmentResponse.of((String) adminService.getSegment(ConfigSegment.APPEARANCE),
				adminService.listSegmentMetadata(ConfigSegment.APPEARANCE));
	}

	/**
	 * PATCH theme 字段。
	 * @param patches 相对段根路径，如 {@code {"theme": "dark"}}，null 值表示删除字段回退默认
	 * @return 新 theme 值
	 */
	@PatchMapping
	public String patch(@RequestBody Map<String, Object> patches) {
		return (String) adminService.patchSegment(ConfigSegment.APPEARANCE, patches);
	}

}
