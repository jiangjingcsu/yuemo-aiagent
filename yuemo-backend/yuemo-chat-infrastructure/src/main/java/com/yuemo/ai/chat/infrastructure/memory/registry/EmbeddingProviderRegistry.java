package com.yuemo.ai.chat.infrastructure.memory.registry;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSettings;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.domain.port.registry.EmbeddingProviderRegistryPort;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Embedding Provider 注册中心 -- 根据 {@link EmbeddingSettings#providers()} 动态初始化所有
 * {@link EmbeddingModel} 实例，并按 {@code memory.embeddingModel} 选择记忆向量化使用的模型组合。
 * <p>
 * 对齐 {@code TtsProviderRegistry} 的设计：启动时预构建 + reload 原子替换 + 按选择模型定位当前
 * provider+model 组合。配置变更后由 {@code EmbeddingConfigChangedListener}（embeddingModels 段 PATCH）
 * 或 memory 段 embeddingModel 变更监听调 {@link #reloadAndProbe()} 探活重建（探活通过才替换引用，
 * 保证「新模型不可用不破坏现有记忆召回」）。
 * </p>
 * <p>
 * <b>无默认、纯用户选择</b>：Embedding 段无 yml 默认值。使用哪个 provider+model 组合由用户在
 * {@code memory.embeddingModel}（{@link ChatSettings.MemorySection}）中选择 —— 不设「出厂默认」，
 * 未选择或未配置 providers 时 {@link #getSelectedEmbeddingModel()} 返回 null，记忆向量功能不启用
 * （由 {@code MemoryVectorStoreConfig} 与 {@code ToolReachabilityAnalyser} 各自降级）。
 * </p>
 * <p>
 * <b>线程安全</b>：重建/热切换经 {@link ReentrantLock} 串行化（虚拟线程池下
 * {@code synchronized} 持锁阻塞会 pin 载体线程），volatile 引用原子替换。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Config as EmbeddingSettings
 *     participant Memory as MemorySection.embeddingModel
 *     participant Factory as EmbeddingProviderFactory
 *     participant Registry as EmbeddingProviderRegistry
 *
 *     Config->>Registry: reloadAndProbe()
 *     loop 每个 provider 的每个模型
 *         Registry->>Factory: create(providerDef, modelDef)
 *         Factory-->>Registry: EmbeddingModel 实例
 *     end
 *     Memory->>Registry: getSelectedModel() → ModelSelector
 *     Registry->>Registry: probe(选择模型) embed 一次
 *     Registry->>Registry: 通过 → volatile 引用替换
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class EmbeddingProviderRegistry implements EmbeddingProviderRegistryPort {

	/** 探活文本（embed 一次即可验证模型可用性与网络连通） */
	private static final String PROBE_TEXT = "ping";

	private final EmbeddingProviderFactory factory;

	private final EmbeddingSettingsProvider settingsProvider;

	private final BusinessConfigHolder configHolder;

	/** 重建/热切换串行化锁（ReentrantLock：虚拟线程池下 synchronized 持锁阻塞会 pin 载体线程） */
	private final ReentrantLock reloadLock = new ReentrantLock();

	private volatile EmbeddingSettings currentSettings;

	/** providerKey -> (modelKey -> EmbeddingModel)，不可变快照原子替换 */
	private volatile Map<String, Map<String, EmbeddingModel>> modelsByProvider;

	/**
	 * 当前生效的模型签名（providerKey|modelKey，构成向量语义标识）。仅在所选组合成功加载后更新； reload
	 * 失败（所选模型不存在/探活失败）时保留旧值，保证与 {@link #getSelectedEmbeddingModel()} 一致的
	 * 「生效模型」视图，避免出现「签名指向新选择、实例仍是旧模型」的不一致。
	 */
	private volatile String effectiveSignature;

	/**
	 * 当前生效的 EmbeddingModel 实例（与 {@link #effectiveSignature} 同源更新）：仅在所选组合成功加载后替换， reload
	 * 失败时保留旧实例 —— 记忆向量化仍使用旧模型，不破坏现有召回。
	 */
	private volatile EmbeddingModel effectiveModel;

	public EmbeddingProviderRegistry(EmbeddingProviderFactory factory, EmbeddingSettingsProvider settingsProvider,
			BusinessConfigHolder configHolder) {
		this.factory = factory;
		this.settingsProvider = settingsProvider;
		this.configHolder = configHolder;
		this.currentSettings = loadSettings();
		this.modelsByProvider = buildModels(this.currentSettings);
		this.effectiveModel = resolveSelected(this.modelsByProvider);
		this.effectiveSignature = resolveSignature(this.modelsByProvider);
		log.info("[EMBEDDING] 注册中心初始化完成，共 {} 个 provider", modelsByProvider.size());
	}

	/** 记忆向量化使用的模型选择（provider + model，来自 memory.embeddingModel），未选择时返回 null */
	public ModelSelector getSelectedModel() {
		BusinessConfigSnapshot snapshot = configHolder.current();
		if (snapshot == null) {
			return null;
		}
		ChatSettings.MemorySection memory = snapshot.memory();
		return memory == null ? null : memory.embeddingModel();
	}

	/** 是否已配置至少一个可用的 Embedding provider */
	public boolean hasProviders() {
		return currentSettings != null && !modelsByProvider.isEmpty();
	}

	/** 当前 Embedding 配置快照 */
	public EmbeddingSettings currentSettings() {
		return currentSettings;
	}

	/** 当前生效的模型签名（providerKey|modelKey，构成向量语义标识），未选择/选择模型未成功加载时返回 null */
	public String currentSignature() {
		return effectiveSignature;
	}

	/**
	 * 记忆向量化当前生效的 EmbeddingModel 实例；未选择或选择模型未成功加载时返回 null。 reload 失败保留旧实例 （与
	 * {@link #currentSignature()} 同源，保证「签名↔实例」视图一致）。
	 */
	public EmbeddingModel getSelectedEmbeddingModel() {
		return effectiveModel;
	}

	/**
	 * 回滚生效模型/签名到调用方捕获的旧值（重嵌入中途失败时恢复引用一致性）。
	 * <p>
	 * 仅当 {@link #reloadAndProbe()} 已探活通过并替换引用、但调用方后续的全量重嵌入失败时使用：恢复
	 * {@code effectiveModel}/{@code effectiveSignature} 到旧值，使「旧模型 + 旧索引」视图真实成立
	 * （currentStore 仍为旧 store）。不还原 {@link #modelsByProvider} —— 新 provider 配置仍可用于测试/手动重载，
	 * 记忆向量化模型由 {@code effectiveModel} 决定，二者互不影响。
	 * </p>
	 * @param model 回滚目标模型（调用方在 reloadAndProbe 前捕获的旧实例）
	 * @param signature 回滚目标签名（调用方在 reloadAndProbe 前捕获的旧签名）
	 */
	public void restoreEffective(EmbeddingModel model, String signature) {
		this.effectiveModel = model;
		this.effectiveSignature = signature;
	}

	/**
	 * 基于最新配置重建全部模型实例并探活当前选择的模型，探活通过才替换引用。
	 * <p>
	 * 由 {@code EmbeddingConfigChangedListener}（配置 PATCH）与 memory 段 embeddingModel 变更监听、
	 * {@code MemoryVectorStoreConfig.reload()} 调用：无论模型签名是否变化都刷新实例（如 apiKey
	 * 变化），探活失败抛异常且不替换引用 —— 调用方捕获后 保留旧模型与旧索引，保证「新模型不可用不破坏现有记忆召回」。
	 * </p>
	 * <p>
	 * <b>未选择模型不跳过重建</b>：只要配置了 provider 就重建实例（测试/按需使用可取任意 provider/model），仅选择模型探活依赖
	 * memory.embeddingModel —— 未选择时跳过探活直接替换引用。 修复「添加 provider 未选择模型时 registry
	 * 永远为空、测试报未配置」的问题。
	 * </p>
	 * @return 探活通过的新选择模型实例；未配置 providers 或未选择模型时返回 null（无选择模型则不探活， 由调用方按「未选择模型不重建索引」语义处理）
	 */
	public EmbeddingModel reloadAndProbe() {
		reloadLock.lock();
		try {
			EmbeddingSettings newSettings = loadSettings();
			if (newSettings.providers().isEmpty()) {
				log.info("[EMBEDDING] 未配置任何 provider，清空模型实例");
				this.currentSettings = newSettings;
				this.modelsByProvider = Map.of();
				this.effectiveModel = null;
				this.effectiveSignature = null;
				return null;
			}
			Map<String, Map<String, EmbeddingModel>> candidate = buildModels(newSettings);
			EmbeddingModel selectedModel = probeSelectedIfPresent(newSettings, candidate);
			this.currentSettings = newSettings;
			this.modelsByProvider = candidate;
			this.effectiveModel = selectedModel;
			this.effectiveSignature = resolveSignature(candidate);
			if (selectedModel != null) {
				log.info("[EMBEDDING] 已按新配置重建全部模型并探活选择模型通过");
			}
			else {
				log.info("[EMBEDDING] 已按新配置重建全部模型（未选择 memory.embeddingModel，跳过探活）");
			}
			return selectedModel;
		}
		finally {
			reloadLock.unlock();
		}
	}

	/** 若配置了有效选择模型组合，校验存在并探活一次；否则返回 null（不探活） */
	private EmbeddingModel probeSelectedIfPresent(EmbeddingSettings settings,
			Map<String, Map<String, EmbeddingModel>> candidate) {
		ModelSelector selector = getSelectedModel();
		if (selector == null || selector.provider() == null || selector.model() == null) {
			return null;
		}
		Map<String, EmbeddingModel> selectedProviderModels = candidate.get(selector.provider());
		if (selectedProviderModels == null) {
			throw new IllegalStateException("memory.embeddingModel.provider 不存在: " + selector.provider());
		}
		EmbeddingModel selectedModel = selectedProviderModels.get(selector.model());
		if (selectedModel == null) {
			throw new IllegalStateException("memory.embeddingModel.model 不存在: " + selector.model());
		}
		probe(selectedModel);
		return selectedModel;
	}

	/** 从快照解析当前选择组合的模型实例；未选择或所选组合未加载时返回 null */
	private EmbeddingModel resolveSelected(Map<String, Map<String, EmbeddingModel>> snapshot) {
		ModelSelector selector = getSelectedModel();
		if (selector == null || selector.provider() == null || selector.model() == null) {
			return null;
		}
		Map<String, EmbeddingModel> models = snapshot.get(selector.provider());
		return models == null ? null : models.get(selector.model());
	}

	/** 解析快照中当前选择组合的签名；未选择或所选组合未加载时返回 null */
	private String resolveSignature(Map<String, Map<String, EmbeddingModel>> snapshot) {
		ModelSelector selector = getSelectedModel();
		if (selector == null || selector.provider() == null || selector.model() == null) {
			return null;
		}
		Map<String, EmbeddingModel> models = snapshot.get(selector.provider());
		if (models != null && models.containsKey(selector.model())) {
			return selector.provider() + "|" + selector.model();
		}
		return null;
	}

	/**
	 * 实现端口：幂等全量重建所有模型实例（对齐 {@code TtsProviderRegistry.reload()}，不探活）。
	 * <p>
	 * 由设置页「Embedding 重载」触发 —— 用户手动编辑 settings.json 后主动刷新实例让新配置生效。
	 * </p>
	 */
	@Override
	public void reload() {
		reloadLock.lock();
		try {
			EmbeddingSettings newSettings = loadSettings();
			Map<String, Map<String, EmbeddingModel>> newModels = buildModels(newSettings);
			this.currentSettings = newSettings;
			this.modelsByProvider = newModels;
			this.effectiveModel = resolveSelected(newModels);
			this.effectiveSignature = resolveSignature(newModels);
			log.info("[EMBEDDING] reload 完成，共 {} 个 provider", newModels.size());
		}
		finally {
			reloadLock.unlock();
		}
	}

	/**
	 * 测试 Embedding（设置页「测试」按钮调用）。
	 * <p>
	 * 解析 provider/model（缺省走 memory.embeddingModel 选择，再兜底第一个），对测试文本 embed 一次， 返回维度与前
	 * {@link EmbeddingTestResult#SAMPLE_SIZE} 维分量与耗时。
	 * </p>
	 */
	@Override
	public EmbeddingTestResult testEmbedding(String providerKey, String modelKey, String text) {
		EmbeddingModel model = resolveModel(providerKey, modelKey);
		long start = System.nanoTime();
		float[] vector = model.embed(text == null ? "" : text);
		long costMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		int dims = vector.length;
		float[] sample = Arrays.copyOf(vector, Math.min(EmbeddingTestResult.SAMPLE_SIZE, dims));
		return new EmbeddingTestResult(dims, sample, costMs);
	}

	/**
	 * 解析 provider/model 对应的 EmbeddingModel 实例。
	 * <p>
	 * providerKey 缺省 → memory.embeddingModel.provider → 第一个 provider；modelKey 缺省 →
	 * memory.embeddingModel.model （且 provider 匹配时）→ 该 provider 第一个模型。找不到时抛异常，由全局异常处理器翻译为
	 * 500。
	 * </p>
	 */
	private EmbeddingModel resolveModel(String providerKey, String modelKey) {
		Map<String, Map<String, EmbeddingModel>> snapshot = modelsByProvider;
		if (snapshot.isEmpty()) {
			throw new IllegalStateException("未配置任何 Embedding provider，请先在 Embedding 配置中添加");
		}
		String resolvedProvider = providerKey;
		if (resolvedProvider == null || resolvedProvider.isBlank()) {
			ModelSelector selector = getSelectedModel();
			resolvedProvider = selector != null && selector.provider() != null ? selector.provider()
					: snapshot.keySet().iterator().next();
		}
		Map<String, EmbeddingModel> models = snapshot.get(resolvedProvider);
		if (models == null) {
			throw new IllegalStateException("指定的 Embedding provider 不存在: " + resolvedProvider);
		}
		String resolvedModel = modelKey;
		if (resolvedModel == null || resolvedModel.isBlank()) {
			ModelSelector selector = getSelectedModel();
			if (selector != null && resolvedProvider.equals(selector.provider()) && selector.model() != null) {
				resolvedModel = selector.model();
			}
			else {
				resolvedModel = models.keySet().iterator().next();
			}
		}
		EmbeddingModel model = models.get(resolvedModel);
		if (model == null) {
			throw new IllegalStateException("指定的 Embedding 模型不存在: " + resolvedModel);
		}
		return model;
	}

	/** 探活：embed 一次短文本，模型不可用/网络不通时抛异常 */
	private void probe(EmbeddingModel candidate) {
		candidate.embed(PROBE_TEXT);
	}

	private EmbeddingSettings loadSettings() {
		return settingsProvider.load();
	}

	private Map<String, Map<String, EmbeddingModel>> buildModels(EmbeddingSettings settings) {
		if (settings == null || settings.providers() == null || settings.providers().isEmpty()) {
			return Map.of();
		}
		Map<String, Map<String, EmbeddingModel>> result = new HashMap<>();
		settings.providers().forEach((providerKey, def) -> {
			Map<String, EmbeddingModel> modelMap = new HashMap<>();
			def.models().forEach((modelKey, modelDef) -> {
				try {
					modelMap.put(modelKey, factory.create(def, modelDef));
				}
				catch (Exception e) {
					log.warn("[EMBEDDING] provider {} 模型 {} 初始化失败: {}", providerKey, modelKey, e.getMessage());
				}
			});
			if (!modelMap.isEmpty()) {
				result.put(providerKey, Map.copyOf(modelMap));
			}
		});
		return Map.copyOf(result);
	}

}
