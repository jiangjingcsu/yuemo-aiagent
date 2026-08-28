package com.yuemo.ai.chat.domain.port.config;

import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.ObjectStorageSettings;

/**
 * 对象存储配置端口（domain 层抽象）。
 * <p>
 * 由 infrastructure 层的 {@code ObjectStorageSettingsLoader} 实现，从 settings.json 的
 * {@code objectStorage}
 * 段读取生效值。配置消费端（{@code ObjectStorageRegistry}、{@code ObjectStorageFactory}）直接调用本端口方法， 无需做
 * null 兜底——合并后的各字段必为非 null。
 * </p>
 */
public interface ObjectStorageConfigPort {

	/** 获取当前生效的对象存储配置快照 */
	ObjectStorageSettings current();

	/**
	 * PATCH 对象存储配置段并写盘。
	 * <p>
	 * patches 的 key 相对于 {@code objectStorage} 段根（如
	 * {@code "provider"}、{@code "providers"}）， 非 null 覆盖、null 删除。写盘后发布
	 * {@code ObjectStorageConfigChangedEvent} 触发 {@code ObjectStorageRegistry.reload()}。
	 * </p>
	 * @param patches 字段路径→值（相对 objectStorage 段根）
	 * @return 写盘后的新配置快照
	 */
	ObjectStorageSettings patchAndSave(Map<String, Object> patches);

}
