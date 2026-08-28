package com.yuemo.ai.chat.domain.port.registry;

import java.util.List;
import java.util.Optional;

import com.yuemo.ai.chat.domain.model.configuration.Delivery;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

/**
 * 模型注册中心端口：查询可用模型列表及默认模型。
 * <p>
 * 由 infrastructure 层实现，提供已配置的所有提供商及其模型信息， 以及请求未指定模型时使用的默认模型（由用户级配置文件 settings.json 中的
 * defaultModel 字段决定，fallback 到第一个 provider 的第一个 model）。
 * </p>
 */
public interface ModelRegistry extends Reloadable {

	/** 获取所有可用模型（按 provider 分组） */
	List<ProviderModels> listAvailableModels();

	/**
	 * 获取默认模型（请求未指定 provider/model 时使用）。
	 * @return 默认模型信息；未配置任何 provider 时返回 null
	 */
	DefaultModel defaultModel();

	/**
	 * 按模型名跨所有 provider 查找首个匹配的 ModelSelector。
	 * <p>
	 * 用于 Agent 配置的模型名解析：Agent 仅声明模型名（不绑定 provider），运行时在此跨 provider 查找首个匹配的模型。
	 * 找不到时调用方应回退到主聊天模型。
	 * </p>
	 * @param modelName 模型名（纯名，不含 provider）
	 * @return 匹配的 ModelSelector；未找到返回 empty
	 */
	Optional<ModelSelector> findByModelName(String modelName);

	/** 提供商及其模型列表 */
	record ProviderModels(String provider, String providerName, List<ModelInfo> models) {
	}

	/**
	 * 单个模型信息。
	 *
	 * @param model 模型标识
	 * @param displayName 显示名称
	 * @param multimodal 是否支持多模态（图片输入等）
	 * @param delivery 投递方式（mode=url 经对象存储上传 / mode=base64 直接编码），决定多模态附件如何传递给 LLM
	 */
	record ModelInfo(String model, String displayName, boolean multimodal, Delivery delivery) {
	}

	/**
	 * 默认模型信息（用于前端展示默认模型名 + 发送时显式传默认 provider/model）。
	 *
	 * @param provider 提供商标识
	 * @param providerName 提供商显示名称
	 * @param model 模型标识
	 * @param displayName 模型显示名称
	 * @param multimodal 是否支持多模态（图片输入等）
	 * @param delivery 投递方式（mode=url 经对象存储上传 / mode=base64 直接编码），决定多模态附件如何传递给 LLM
	 */
	record DefaultModel(String provider, String providerName, String model, String displayName, boolean multimodal,
			Delivery delivery) {
	}

}
