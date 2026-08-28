package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.domain.model.configuration.ModelSegmentValue;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型配置 Controller（providers + defaultModel + defaultAgent 段）。
 * <p>
 * 对应前端设置页「模型配置」tab，管理 LLM 提供商映射与默认模型/Agent。 PATCH 后通过
 * {@code ModelConfigChangedEvent} 触发 {@code ChatModelRegistry.reload()} 重建所有 ChatModel/ChatClient。
 * </p>
 * <p>
 * model 段无 yml 默认值，不走 {@code BusinessConfigHolder} 合并；无标量字段元数据（providers/defaultModel/
 * defaultAgent 各为整体替换的复杂对象）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/model"] --> B["getSegment(MODEL) 返回 ModelSegmentValue"]
 *     C["PATCH /api/config/model"] --> D["patchSegment(MODEL, {providers: {...}})"]
 *     D --> E["写盘 + 发布 ModelConfigChangedEvent"]
 *     E --> F["ModelConfigChangedListener → ChatModelRegistry.reload"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/model")
public class ModelConfigController {

	private final AdminApplicationService adminService;

	public ModelConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 model 段三字段（providers + defaultModel + defaultAgent，无元数据） */
	@GetMapping
	public SegmentResponse<ModelSegmentValue> get() {
		return SegmentResponse.of((ModelSegmentValue) adminService.getSegment(ConfigSegment.MODEL),
				adminService.listSegmentMetadata(ConfigSegment.MODEL));
	}

	/**
	 * PATCH model 段字段。
	 * @param patches 相对段根路径，三个 key 各为整体替换：{@code {"providers": {...}}}、
	 * {@code {"defaultModel": {"provider": "...", "model":
	 * "..."}}}、{@code {"defaultAgent": "..."}}
	 * @return 新 model 段值
	 */
	@PatchMapping
	public ModelSegmentValue patch(@RequestBody Map<String, Object> patches) {
		return (ModelSegmentValue) adminService.patchSegment(ConfigSegment.MODEL, patches);
	}

}
