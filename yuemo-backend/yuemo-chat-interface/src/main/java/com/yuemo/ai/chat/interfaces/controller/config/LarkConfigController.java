package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.channel.LarkConfigUpdateService;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 飞书通道配置 Controller（lark 段）。
 * <p>
 * 对应前端设置页「网关」tab 的飞书连接器卡片，读写飞书通道的启用开关、应用凭证、白名单、节流、私聊目录。
 * PATCH 后由 {@code LarkConfigSettingsLoader} 发布 {@code LarkConfigChangedEvent} 触发
 * {@code LarkChannelService.reconfigure()} 让连接配置热生效。
 * </p>
 * <p>
 * <b>原子 PATCH（开启即验证）</b>：PATCH 统一委托 {@link LarkConfigUpdateService#patchAndVerify}——
 * 开启通道或启用中变更凭证时，后端先验证凭证、失败抛 {@code BusinessException}（映射 422）且不落盘
 * （见 {@code GlobalExceptionHandler}）。不再提供独立 /verify 端点，前端的「开启开关」即是验证+启用的一次原子动作。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/lark"] --> B["configStore.current() 返回 LarkConfig"]
 *     C["PATCH /api/config/lark"] --> D["LarkConfigUpdateService.patchAndVerify(patches)"]
 *     D --> E{"开启或凭证变更?"}
 *     E -- "否 / 校验通过" --> F["configStore.patchAndSave + 发布 LarkConfigChangedEvent"]
 *     E -- "校验失败" --> G["抛 BusinessException(LARK_CREDENTIAL_INVALID) → HTTP 422 且不落盘"]
 *     F --> H["LarkChannelService.reconfigure 热生效"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/lark")
public class LarkConfigController {

	private final LarkConfigStore configStore;

	private final LarkConfigUpdateService updateService;

	public LarkConfigController(LarkConfigStore configStore, LarkConfigUpdateService updateService) {
		this.configStore = configStore;
		this.updateService = updateService;
	}

	/** 获取飞书配置快照（未配置时返回关闭态默认值） */
	@GetMapping
	public LarkConfig get() {
		return configStore.current();
	}

	/**
	 * PATCH 飞书配置段（原子：开启/改凭证时先验证后落盘，验证失败返回 422 且不生效）。
	 * @param patches 相对段根路径，key 如 {@code "enabled"}（布尔开关）、{@code "appId"}、
	 * {@code "allowedUserIds"}（List）、{@code "patchThrottleMillis"}（数字）
	 * @return 新配置快照
	 */
	@PatchMapping
	public LarkConfig patch(@RequestBody Map<String, Object> patches) {
		return updateService.patchAndVerify(patches);
	}

}
