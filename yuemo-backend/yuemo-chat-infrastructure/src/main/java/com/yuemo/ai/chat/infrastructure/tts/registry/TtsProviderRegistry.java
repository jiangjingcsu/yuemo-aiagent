package com.yuemo.ai.chat.infrastructure.tts.registry;

import java.util.HashMap;
import java.util.Map;

import com.yuemo.ai.chat.domain.model.configuration.TtsDefaultModel;
import com.yuemo.ai.chat.domain.model.configuration.TtsSettings;
import com.yuemo.ai.chat.domain.port.gateway.TtsSettingsProvider;
import com.yuemo.ai.chat.domain.port.registry.TtsProviderRegistryPort;
import com.yuemo.ai.chat.domain.port.tts.TtsProvider;
import com.yuemo.ai.chat.domain.port.tts.TtsProviderSupport;

import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;

/**
 * TTS Provider 注册中心 -- 根据 TtsSettings.providers 配置动态初始化所有 TtsProvider 实例。
 * <p>
 * 对齐 {@code ChatModelRegistry} 的设计：启动时预构建 + reload 原子替换 + 按 defaultModel 选择当前
 * provider+model 组合。配置变更后由 {@code TtsConfigChangedListener} 调 {@link #reload()} 重建。
 * </p>
 * <p>
 * 依赖独立的 {@link TtsSettingsProvider}（而非 {@code ChatSettingsProvider}）读取 TTS 配置， 使 TTS 配置体系
 * 与 LLM 配置体系彻底解耦。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Config as TtsSettings
 *     participant Factory as TtsProviderFactory
 *     participant Registry as TtsProviderRegistry
 *
 *     Config->>Registry: reload()
 *     loop 每个 provider
 *         Registry->>Factory: create(TtsProviderDefinition)
 *         Factory-->>Registry: TtsProvider 实例
 *     end
 *     Registry->>Registry: volatile providers = Map.copyOf
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class TtsProviderRegistry implements TtsProviderRegistryPort {

	private final TtsProviderFactory factory;

	private final TtsSettingsProvider settingsProvider;

	private volatile TtsSettings currentSettings;

	private volatile Map<String, TtsProvider> providers;

	public TtsProviderRegistry(TtsProviderFactory factory, TtsSettingsProvider settingsProvider) {
		this.factory = factory;
		this.settingsProvider = settingsProvider;
		this.currentSettings = loadTtsSettings();
		this.providers = buildProviders(this.currentSettings);
		log.info("[TTS] 注册中心初始化完成，共 {} 个 provider", providers.size());
	}

	/**
	 * 获取默认模型选择器（provider + model 组合）。
	 * @return 默认模型选择器，未配置时返回 null
	 */
	public TtsDefaultModel getDefaultModel() {
		if (currentSettings == null) {
			return null;
		}
		return currentSettings.defaultModel();
	}

	/**
	 * 获取默认 provider 实例（defaultModel.provider 对应的实例）。
	 * @return 默认 TtsProvider，未配置或不存在时返回 null
	 */
	public TtsProvider getDefaultProvider() {
		TtsDefaultModel defaultModel = getDefaultModel();
		if (defaultModel == null || defaultModel.provider() == null) {
			return providers.values().stream().findFirst().orElse(null);
		}
		TtsProvider provider = providers.get(defaultModel.provider());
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
		TtsDefaultModel defaultModel = getDefaultModel();
		return defaultModel == null ? null : defaultModel.model();
	}

	/**
	 * 按 key 获取 provider 实例。
	 * @param providerKey provider 标识
	 * @return TtsProvider 实例，不存在时返回 null
	 */
	public TtsProvider getProvider(String providerKey) {
		if (providerKey == null || providerKey.isBlank()) {
			return null;
		}
		return providers.get(providerKey);
	}

	/**
	 * 是否已配置至少一个可用的 TTS provider。
	 * <p>
	 * TTS 开关已 per-session 化，此处仅表示"是否具备 TTS 能力"（有 provider）， 具体是否合成播放由各 session 的
	 * {@code ttsEnabled} 决定。
	 * </p>
	 */
	public boolean hasProviders() {
		return currentSettings != null && !providers.isEmpty();
	}

	/**
	 * 获取当前 TTS 设置（含 bufferSizeChars 等配置）。
	 */
	public TtsSettings currentSettings() {
		return currentSettings;
	}

	/**
	 * 重新加载配置并重建所有 provider 实例（原子替换 volatile 引用）。
	 */
	public void reload() {
		TtsSettings newSettings = loadTtsSettings();
		Map<String, TtsProvider> newProviders = buildProviders(newSettings);
		this.currentSettings = newSettings;
		this.providers = newProviders;
		log.info("[TTS] reload 完成，共 {} 个 provider", newProviders.size());
	}

	private TtsSettings loadTtsSettings() {
		return settingsProvider.load();
	}

	private Map<String, TtsProvider> buildProviders(TtsSettings ttsSettings) {
		if (ttsSettings == null || ttsSettings.providers() == null || ttsSettings.providers().isEmpty()) {
			return Map.of();
		}
		Map<String, TtsProvider> result = new HashMap<>();
		ttsSettings.providers().forEach((name, def) -> {
			try {
				TtsProvider provider = factory.create(def);
				result.put(name, provider);
			}
			catch (Exception e) {
				log.warn("[TTS] provider {} 初始化失败: {}", name, e.getMessage());
			}
		});
		return Map.copyOf(result);
	}

	/**
	 * 解析 provider：优先使用传入的 providerKey，为 null 时使用 defaultModel.provider， 仍为空时取 providers
	 * 中第一个（兜底）。
	 */
	public TtsProvider resolveProvider(String providerKey) {
		Map<String, TtsProvider> snapshot = providers;
		if (snapshot.isEmpty()) {
			throw new IllegalStateException("未配置任何 TTS provider，请先在 TTS 配置中添加");
		}
		TtsProvider provider;
		if (providerKey != null && !providerKey.isBlank()) {
			provider = snapshot.get(providerKey);
			if (provider == null) {
				throw new IllegalStateException("指定的 TTS provider 不存在: " + providerKey);
			}
		}
		else {
			provider = getDefaultProvider();
			if (provider == null) {
				throw new IllegalStateException("未配置 defaultModel，请在 TTS 配置中指定或选择测试 provider");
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
		TtsDefaultModel defaultModel = getDefaultModel();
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

	/**
	 * 返回所有已注册 provider 的环境自检结果（供设置页展示"是否支持 + 原因 + 引导"）。
	 * @return Map<providerKey, TtsProviderSupport>
	 */
	public Map<String, TtsProviderSupport> checkAllSupport() {
		Map<String, TtsProvider> snapshot = providers;
		Map<String, TtsProviderSupport> result = new HashMap<>(snapshot.size());
		snapshot.forEach((key, provider) -> result.put(key, provider.checkSupport()));
		return Map.copyOf(result);
	}

}
