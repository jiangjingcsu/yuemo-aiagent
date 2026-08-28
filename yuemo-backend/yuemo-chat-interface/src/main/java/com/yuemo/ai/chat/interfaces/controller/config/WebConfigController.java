package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort.Web;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网络工具配置 Controller（web 段）。
 * <p>
 * 对应前端设置页「网络搜索/抓取」tab，管理 WebSearch/WebFetch 的 provider 与超时等配置（原 tools 段 web 子段已抽离）。
 * 无副作用，PATCH 仅写盘+合并生效，不发事件。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/web"] --> B["getSegment(WEB) 返回 tools().web()"]
 *     C["PATCH /api/config/web"] --> D["patchSegment(WEB, {search.provider: bocha})"]
 *     D --> E["写盘 + 合并 + 无事件"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/web")
public class WebConfigController {

	private final AdminApplicationService adminService;

	public WebConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 web 段生效值 + web 段字段元数据 */
	@GetMapping
	public SegmentResponse<Web> get() {
		return SegmentResponse.of((Web) adminService.getSegment(ConfigSegment.WEB),
				adminService.listSegmentMetadata(ConfigSegment.WEB));
	}

	/**
	 * PATCH web 段字段。
	 * @param patches 相对段根路径，如 {@code {"search.provider": "bocha"}}（不是
	 * {@code {"tools.web.search.provider": ...}}），null 值表示删除字段回退 yml 默认
	 * @return 新 web 段生效值
	 */
	@PatchMapping
	public Web patch(@RequestBody Map<String, Object> patches) {
		return (Web) adminService.patchSegment(ConfigSegment.WEB, patches);
	}

}