package com.yuemo.ai.chat.interfaces.dto;

import java.util.List;

import com.yuemo.ai.chat.domain.model.configuration.Delivery;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;

/**
 * 模型列表响应 DTO。
 *
 * @param providers 提供商及其模型列表
 * @param defaultModel 默认模型（请求未指定 provider/model 时使用），未配置任何 provider 时为 null
 */
public record ModelResponse(List<ProviderModels> providers, DefaultModel defaultModel) {

	/** 从 ModelRegistry 类型转换 */
	public static ModelResponse from(List<ModelRegistry.ProviderModels> providers, ModelRegistry.DefaultModel src) {
		List<ProviderModels> providerList = providers.stream()
			.map(p -> new ProviderModels(p.provider(), p.providerName(),
					p.models()
						.stream()
						.map(m -> new ModelInfo(m.model(), m.displayName(), m.multimodal(), m.delivery()))
						.toList()))
			.toList();
		DefaultModel defaultModel = src != null ? new DefaultModel(src.provider(), src.providerName(), src.model(),
				src.displayName(), src.multimodal(), src.delivery()) : null;
		return new ModelResponse(providerList, defaultModel);
	}

	/** 提供商及其模型列表 */
	public record ProviderModels(String provider, String providerName, List<ModelInfo> models) {
	}

	/** 单个模型信息 */
	public record ModelInfo(String model, String displayName, boolean multimodal, Delivery delivery) {
	}

	/** 默认模型信息 */
	public record DefaultModel(String provider, String providerName, String model, String displayName,
			boolean multimodal, Delivery delivery) {
	}

}
