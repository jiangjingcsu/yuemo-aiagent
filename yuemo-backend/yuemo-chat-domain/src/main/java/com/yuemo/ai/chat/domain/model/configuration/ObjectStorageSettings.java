package com.yuemo.ai.chat.domain.model.configuration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 对象存储配置段（顶级 record，独立于 ChatSettings/TtsSettings/AsrSettings）。
 * <p>
 * 对应 settings.json 的 {@code objectStorage} 字段，仅保存 provider 定义 Map。启用的 provider 由 各模型自身通过
 * {@code Delivery.provider} 指定，不再存在全局"当前 provider"概念。配置加载/缓存/变更通知 由独立的
 * {@code ObjectStorageSettingsLoader} 负责。
 * </p>
 *
 * @param providers 后端定义映射（key 为提商标识，value 为后端定义），非 null（空时为空 Map）
 */
public record ObjectStorageSettings(Map<String, ObjectStorageProviderDefinition> providers) {

	public ObjectStorageSettings {
		providers = providers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(providers));
	}

	/** 默认空配置（未配置对象存储时使用） */
	public static ObjectStorageSettings empty() {
		return new ObjectStorageSettings(Map.of());
	}

	/** 是否未配置任何 provider */
	public boolean isEmpty() {
		return providers.isEmpty();
	}

	/** 按 key 获取后端定义；key 为 null/空白或未匹配时返回 null */
	public ObjectStorageProviderDefinition getProviderDef(String key) {
		if (key == null || key.isBlank()) {
			return null;
		}
		return providers.get(key);
	}

	/** 第一个后端定义（用于未指定 provider 时的回退）；无任何配置时返回 null */
	public ObjectStorageProviderDefinition firstProvider() {
		return providers.values().stream().findFirst().orElse(null);
	}
}