package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.AsrSegmentValue;
import com.yuemo.ai.chat.domain.model.configuration.ConfigSegment;
import com.yuemo.ai.chat.interfaces.dto.SegmentResponse;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ASR 配置 Controller（enabled + defaultModel + providers 段）。
 * <p>
 * 对应前端设置页「ASR 语音识别」tab，管理 ASR 提供商映射与默认 provider/model。 PATCH 后通过
 * {@code AsrConfigChangedEvent} 触发 {@code AsrProviderRegistry.reload()} 重建所有 AsrProvider 实例。
 * </p>
 * <p>
 * ASR 段已统一纳入 {@link ConfigSegment} 体系，走通用
 * {@link AdminApplicationService#getSegment(ConfigSegment)}/{@code patchSegment(...)}
 * 路由（与 model 段一致）。无 yml 默认值，不走 {@code ChatSettingsProvider} 合并；无标量字段元数据
 * （providers/defaultModel/enabled 各为整体替换的复杂对象）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/asr"] --> B["getSegment(ASR) 返回 AsrSegmentValue"]
 *     C["PATCH /api/config/asr"] --> D["patchSegment(ASR, {providers: {...}})"]
 *     D --> E["写盘 + 发布 AsrConfigChangedEvent"]
 *     E --> F["AsrConfigChangedListener -> AsrProviderRegistry.reload"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/asr")
public class AsrConfigController {

	private final AdminApplicationService adminService;

	public AsrConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取 ASR 段三字段（enabled + defaultModel + providers，无元数据） */
	@GetMapping
	public SegmentResponse<AsrSegmentValue> get() {
		return SegmentResponse.of((AsrSegmentValue) adminService.getSegment(ConfigSegment.ASR),
				adminService.listSegmentMetadata(ConfigSegment.ASR));
	}

	/**
	 * PATCH ASR 段字段。
	 * @param patches 相对段根路径，三个 key 各为整体替换：{@code {"enabled": true}}、
	 * {@code {"defaultModel": {"provider": "dashscope", "model":
	 * "paraformer"}}}、{@code {"providers": {...}}}
	 * @return 新 ASR 段值
	 */
	@PatchMapping
	public AsrSegmentValue patch(@RequestBody Map<String, Object> patches) {
		return (AsrSegmentValue) adminService.patchSegment(ConfigSegment.ASR, patches);
	}

}