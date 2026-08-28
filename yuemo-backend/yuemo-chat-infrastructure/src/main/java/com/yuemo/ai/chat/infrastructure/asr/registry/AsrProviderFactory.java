package com.yuemo.ai.chat.infrastructure.asr.registry;

import com.yuemo.ai.chat.domain.model.configuration.AsrProviderDefinition;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.storage.ObjectStoragePort;
import com.yuemo.ai.chat.infrastructure.asr.provider.dashscope.DashScopeAsrProvider;
import com.yuemo.ai.chat.infrastructure.asr.provider.system.SystemAsrProvider;
import com.yuemo.ai.chat.infrastructure.asr.provider.volcengine.VolcengineAsrProvider;

import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/**
 * ASR Provider 工厂 -- 根据 {@link AsrProviderDefinition#type()} 创建对应的 {@link AsrProvider}
 * 实例。
 * <p>
 * 新增 provider 类型只需在本工厂的 switch 中加 case + 对应实现类，不改配置结构。
 * </p>
 * <p>
 * ponytail: 简单 switch 工厂，provider 类型有限且稳定，无需注册中心模式。 类型增多时可重构为 Map&lt;String,
 * Function&lt;AsrProviderDefinition, AsrProvider&gt;&gt; 注册中心。
 * </p>
 */
@Component
public class AsrProviderFactory {

	private final ObjectMapper objectMapper;

	private final ObjectStoragePort storage;

	public AsrProviderFactory(ObjectMapper objectMapper, ObjectStoragePort storage) {
		this.objectMapper = objectMapper;
		this.storage = storage;
	}

	/**
	 * 根据 provider 定义创建 AsrProvider 实例。
	 * @param def provider 定义（type/baseUrl/apiKey/models 等）
	 * @return AsrProvider 实例
	 * @throws IllegalStateException 未知 type 时
	 */
	public AsrProvider create(AsrProviderDefinition def) {
		// 对象存储已无"单一全局启用 provider"，注入的 ObjectStoragePort(注册表) 按 resolve(null) 回退到第一个已配置
		// provider
		ObjectStoragePort storage = this.storage;
		return switch (def.type()) {
			case "dashscope" -> new DashScopeAsrProvider(def, storage);
			case "volcengine" -> new VolcengineAsrProvider(def, objectMapper, storage);
			case "system" -> new SystemAsrProvider(def, storage);
			default -> throw new IllegalStateException("未知 ASR provider 类型: " + def.type());
		};
	}

}