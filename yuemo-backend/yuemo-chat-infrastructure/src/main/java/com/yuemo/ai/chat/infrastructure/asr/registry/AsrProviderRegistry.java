package com.yuemo.ai.chat.infrastructure.asr.registry;

import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.AsrDefaultModel;
import com.yuemo.ai.chat.domain.model.configuration.AsrSettings;
import com.yuemo.ai.chat.domain.port.asr.AsrProvider;
import com.yuemo.ai.chat.domain.port.gateway.AsrSettingsProvider;
import com.yuemo.ai.chat.domain.port.registry.AsrProviderRegistryPort;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;

/**
 * ASR Provider 注册中心 -- 根据 {@link AsrSettings#providers()} 配置动态初始化所有 {@link AsrProvider} 实例。
 * <p>
 * 对齐 {@code TtsProviderRegistry} 的设计：启动时预构建 + reload 原子替换 + 按 defaultModel 选择当前
 * provider+model 组合。配置变更后由 {@code AsrConfigChangedListener} 调 {@link #reload()} 重建。
 * </p>
 * <p>
 * 依赖独立的 {@link AsrSettingsProvider}（而非 {@code ChatSettingsProvider}）读取 ASR 配置， 使 ASR 配置体系
 * 与 LLM/TTS 配置体系彻底解耦。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Config as AsrSettings
 *     participant Factory as AsrProviderFactory
 *     participant Registry as AsrProviderRegistry
 *
 *     Config->>Registry: reload()
 *     loop 每个 provider
 *         Registry->>Factory: create(AsrProviderDefinition)
 *         Factory-->>Registry: AsrProvider 实例
 *     end
 *     Registry->>Registry: volatile providers = Map.copyOf
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class AsrProviderRegistry implements AsrProviderRegistryPort {

	private final AsrProviderFactory factory;

	private final AsrSettingsProvider settingsProvider;

	private volatile AsrSettings currentSettings;

	private volatile Map<String, AsrProvider> providers;

	public AsrProviderRegistry(AsrProviderFactory factory, AsrSettingsProvider settingsProvider) {
		this.factory = factory;
		this.settingsProvider = settingsProvider;
		this.currentSettings = loadAsrSettings();
		this.providers = buildProviders(this.currentSettings);
		log.info("[ASR] 注册中心初始化完成，共 {} 个 provider", providers.size());
	}

	/**
	 * 获取默认模型选择器（provider + model 组合）。
	 * @return 默认模型选择器，未配置时返回 null
	 */
	public AsrDefaultModel getDefaultModel() {
		if (currentSettings == null) {
			return null;
		}
		return currentSettings.defaultModel();
	}

	/**
	 * 获取默认 provider 实例（defaultModel.provider 对应的实例）。
	 * @return 默认 AsrProvider，未配置或不存在时返回 null
	 */
	public AsrProvider getDefaultProvider() {
		AsrDefaultModel defaultModel = getDefaultModel();
		if (defaultModel == null || defaultModel.provider() == null) {
			return providers.values().stream().findFirst().orElse(null);
		}
		AsrProvider provider = providers.get(defaultModel.provider());
		if (provider == null) {
			return providers.values().stream().findFirst().orElse(null);
		}
		return provider;
	}

	/**
	 * 获取默认模型 key（defaultModel.model）。
	 * @return 默认模型 key，未配置时返回 null
	 */
	public String getDefaultModelKey() {
		AsrDefaultModel defaultModel = getDefaultModel();
		return defaultModel == null ? null : defaultModel.model();
	}

	/**
	 * 按 key 获取 provider 实例。
	 * @param providerKey provider 标识
	 * @return AsrProvider 实例，不存在时返回 null
	 */
	public AsrProvider getProvider(String providerKey) {
		if (providerKey == null || providerKey.isBlank()) {
			return null;
		}
		return providers.get(providerKey);
	}

	/**
	 * 是否已配置至少一个可用的 ASR provider。
	 * <p>
	 * ASR 无全局开关，是否启用由前端按麦克风进入语音模式触发；此处仅表示 "是否具备 ASR 能力"（有 provider）。
	 * </p>
	 */
	public boolean hasProviders() {
		return currentSettings != null && !providers.isEmpty();
	}

	/**
	 * 获取当前 ASR 设置。
	 */
	public AsrSettings currentSettings() {
		return currentSettings;
	}

	/**
	 * 重新加载配置并重建所有 provider 实例（原子替换 volatile 引用）。
	 */
	public void reload() {
		AsrSettings newSettings = loadAsrSettings();
		Map<String, AsrProvider> newProviders = buildProviders(newSettings);
		this.currentSettings = newSettings;
		this.providers = newProviders;
		log.info("[ASR] reload 完成，共 {} 个 provider", newProviders.size());
	}

	private AsrSettings loadAsrSettings() {
		return settingsProvider.load();
	}

	private Map<String, AsrProvider> buildProviders(AsrSettings asrSettings) {
		if (asrSettings == null || asrSettings.providers() == null || asrSettings.providers().isEmpty()) {
			return Map.of();
		}
		Map<String, AsrProvider> result = new HashMap<>();
		asrSettings.providers().forEach((name, def) -> {
			try {
				AsrProvider provider = factory.create(def);
				result.put(name, provider);
			}
			catch (Exception e) {
				log.warn("[ASR] provider {} 初始化失败: {}", name, e.getMessage());
			}
		});
		return Map.copyOf(result);
	}

	/**
	 * 解析 provider：优先使用传入的 providerKey，为 null 时使用 defaultModel.provider， 仍为空时取 providers
	 * 中第一个（兜底）。
	 */
	public AsrProvider resolveProvider(String providerKey) {
		Map<String, AsrProvider> snapshot = providers;
		if (snapshot.isEmpty()) {
			throw new IllegalStateException("未配置任何 ASR provider，请先在 ASR 配置中添加");
		}
		AsrProvider provider;
		if (providerKey != null && !providerKey.isBlank()) {
			provider = snapshot.get(providerKey);
			if (provider == null) {
				throw new IllegalStateException("指定的 ASR provider 不存在: " + providerKey);
			}
		}
		else {
			provider = getDefaultProvider();
			if (provider == null) {
				throw new IllegalStateException("未配置 defaultModel，请在 ASR 配置中指定或选择测试 provider");
			}
		}
		return provider;
	}

	/**
	 * 解析 modelKey：优先使用传入的 modelKey，为 null 时使用 defaultModel.model（且 provider 匹配时）。
	 */
	public String resolveModelKey(String providerKey, String modelKey) {
		if (modelKey != null && !modelKey.isBlank()) {
			return modelKey;
		}
		AsrDefaultModel defaultModel = getDefaultModel();
		if (defaultModel == null) {
			return null;
		}
		// 仅当 providerKey 匹配 defaultModel.provider（或 providerKey 为 null 走默认）时才用
		// defaultModel.model
		if (providerKey == null || providerKey.isBlank() || providerKey.equals(defaultModel.provider())) {
			return defaultModel.model();
		}
		return null;
	}

}