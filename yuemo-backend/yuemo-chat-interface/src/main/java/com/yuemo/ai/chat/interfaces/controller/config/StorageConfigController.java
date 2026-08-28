package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageSettings;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对象存储配置 Controller（providers 段）。
 * <p>
 * 对应前端设置页「存储」tab，仅管理对象存储后端定义映射（providers），无"启用中"概念——启用的后端由各模型通过
 * {@code Delivery.provider} 指定。PATCH 后通过 {@code ObjectStorageConfigChangedEvent} 触发
 * {@code ObjectStorageRegistry.reload()} 重建 ObjectStoragePort 实例。
 * </p>
 * <p>
 * 与 TTS/ASR 配置体系平行：独立的 record（{@link ObjectStorageSettings}）、独立的加载器
 * （{@code ObjectStorageSettingsLoader}）、独立的事件路径。不走 {@code BusinessConfigHolder} 合并体系，
 * 无 yml 默认值。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * flowchart LR
 *     A["GET /api/config/storage"] --> B["getStorageConfig() 返回 ObjectStorageSettings"]
 *     C["PATCH /api/config/storage"] --> D["patchStorageConfig({provider: ...})"]
 *     D --> E["写盘 + 发布 ObjectStorageConfigChangedEvent"]
 *     E --> F["ObjectStorageRegistry.onConfigChanged -> reload"]
 * ```
 * @formatter:on
 */
@RestController
@RequestMapping("/api/config/storage")
public class StorageConfigController {

	private final AdminApplicationService adminService;

	public StorageConfigController(AdminApplicationService adminService) {
		this.adminService = adminService;
	}

	/** 获取对象存储配置（provider + providers，未配置时返回 empty） */
	@GetMapping
	public ObjectStorageSettings get() {
		return adminService.getStorageConfig();
	}

	/**
	 * PATCH 对象存储配置段。
	 * @param patches 相对段根路径，key 如 {@code "providers"}（整体替换后端定义 Map）、
	 * {@code "providers.minio.endpoint"}（嵌套字段）
	 * @return 新配置快照
	 */
	@PatchMapping
	public ObjectStorageSettings patch(@RequestBody Map<String, Object> patches) {
		return adminService.patchStorageConfig(patches);
	}

}
