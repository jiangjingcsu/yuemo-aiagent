package com.yuemo.ai.chat.infrastructure.ai.chat;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 模型注册中心适配器。
 * <p>
 * 实现 domain 层的 {@link ModelRegistry} 端口，从 {@link ChatClientRegistry#currentSettings()}（来自
 * {@code ~/.yuemoagent/settings.json}）读取已配置的所有提供商及其模型。
 * </p>
 * <p>
 * 依赖 {@link ChatClientRegistry} 而非直接持有 {@link ChatSettings}，使 reload 后前端列表同步更新。
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["listAvailableModels()"] --> B["chatClientRegistry.currentSettings()"]
 *     B --> C["遍历 providers"]
 *     C --> D["每个 ProviderDefinition → ProviderModels"]
 *     D --> E["遍历 models 列表 → ModelInfo"]
 *     E --> F["返回 List&lt;ProviderModels&gt;"]
 * ```
 * @formatter:on
 */
@Component
public class YuemoModelRegistryAdapter implements ModelRegistry {

	private final ChatClientRegistry chatClientRegistry;

	public YuemoModelRegistryAdapter(ChatClientRegistry chatClientRegistry) {
		this.chatClientRegistry = chatClientRegistry;
	}

	@Override
	public List<ProviderModels> listAvailableModels() {
		ChatSettings settings = chatClientRegistry.currentSettings();
		ChatSettings.ChatModels cm = settings.chatModels();
		if (cm == null) {
			return List.of();
		}
		return cm.providers().entrySet().stream().map(entry -> {
			String providerKey = entry.getKey();
			ChatSettings.ProviderDefinition def = entry.getValue();
			// ChatSettings.ModelDefinition 的 compact constructor 已保证 displayName
			// 永不为空、delivery 永非空
			List<ModelInfo> models = def.models()
				.stream()
				.map(m -> new ModelInfo(m.model(), m.displayName(), m.multimodal(), m.delivery()))
				.toList();
			return new ProviderModels(providerKey, providerKey, models);
		}).toList();
	}

	/**
	 * 默认模型：直接读 settings.defaultModel（用户在 InputBar 切换模型时持久化到 settings.json）。
	 * <p>
	 * 不再 fallback 到第一个 provider 的第一个 model——defaultModel 为 null 时返回 null， 由调用方决定如何处理
	 * （createSession 时抛配置错误，listModels 时返回 null 表示未配置默认模型）。
	 * </p>
	 * <p>
	 * displayName 从 providers 映射中查找（defaultModel 只存 provider+model 标识，不含 displayName）。
	 * </p>
	 */
	@Override
	public DefaultModel defaultModel() {
		ChatSettings settings = chatClientRegistry.currentSettings();
		ChatSettings.ChatModels cm = settings.chatModels();
		if (cm == null) {
			return null;
		}
		ModelSelector defaultModel = cm.defaultModel();
		if (defaultModel == null) {
			return null;
		}
		ChatSettings.ProviderDefinition def = cm.providers().get(defaultModel.provider());
		if (def == null) {
			return null;
		}
		// 在 provider 的 models 列表中查找匹配的 model 定义，获取 displayName
		ChatSettings.ModelDefinition modelDef = def.models()
			.stream()
			.filter(m -> m.model().equals(defaultModel.model()))
			.findFirst()
			.orElse(null);
		if (modelDef == null) {
			return null;
		}
		// ChatSettings.ModelDefinition 的 compact constructor 已保证 displayName 永不为空（为空时回退到
		// model）、delivery 永非空
		return new DefaultModel(defaultModel.provider(), defaultModel.provider(), defaultModel.model(),
				modelDef.displayName(), modelDef.multimodal(), modelDef.delivery());
	}

	@Override
	public void reload() {
		chatClientRegistry.reload();
	}

	@Override
	public Optional<ModelSelector> findByModelName(String modelName) {
		return chatClientRegistry.findByModelName(modelName);
	}

}
