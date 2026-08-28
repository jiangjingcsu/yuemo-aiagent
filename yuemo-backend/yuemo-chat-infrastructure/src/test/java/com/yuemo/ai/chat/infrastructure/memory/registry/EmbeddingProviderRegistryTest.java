package com.yuemo.ai.chat.infrastructure.memory.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import com.yuemo.ai.chat.domain.enums.MemoryStorageMode;
import com.yuemo.ai.chat.domain.enums.VectorStoreEngine;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingProviderDefinition;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingSettings;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingTestResult;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.EmbeddingSettingsProvider;
import com.yuemo.ai.chat.infrastructure.config.BusinessConfigHolder;

/**
 * {@link EmbeddingProviderRegistry} 测试 —— 覆盖「未选择模型纯用户配置」与「memory.embeddingModel 已选择」两类场景。
 * <p>
 * 回归覆盖：用户仅添加 provider（未在 memory 段选择模型）后，PATCH 触发的 {@code reloadAndProbe()} 必须重建模型实例
 * （不得跳过），否则测试/按需使用会误报「未配置任何 Embedding provider」。
 * </p>
 */
@DisplayName("EmbeddingProviderRegistry 注册中心")
class EmbeddingProviderRegistryTest {

	private static final String PROVIDER_A = "aliyun";

	private static final String MODEL_A = "text-embedding-3-small";

	private static final String PROVIDER_B = "ollama-local";

	private static final String MODEL_B = "nomic-embed-text";

	private EmbeddingSettingsProvider settingsProvider;

	private EmbeddingProviderFactory factory;

	private BusinessConfigHolder configHolder;

	private EmbeddingProviderRegistry registry;

	private EmbeddingModel modelA;

	private EmbeddingModel modelB;

	@BeforeEach
	void setUp() {
		settingsProvider = mock(EmbeddingSettingsProvider.class);
		factory = mock(EmbeddingProviderFactory.class);
		configHolder = mock(BusinessConfigHolder.class);
		modelA = fixedModel(1.0f, 0.0f);
		modelB = fixedModel(0.0f, 1.0f);
		when(factory.create(any(EmbeddingProviderDefinition.class), eq(modelDef(MODEL_A)))).thenReturn(modelA);
		when(factory.create(any(EmbeddingProviderDefinition.class), eq(modelDef(MODEL_B)))).thenReturn(modelB);
		registry = new EmbeddingProviderRegistry(factory, settingsProvider, configHolder);
	}

	@Test
	@DisplayName("未选择模型时 reloadAndProbe 仍重建实例，测试可取第一个 provider/model")
	void 未选择模型时重建实例测试可用() {
		when(settingsProvider.load()).thenReturn(settings(Map.of(PROVIDER_A, providerA())));
		stubSelected(null);

		// 修复前：未选择模型直接跳过重建，testEmbedding 抛「未配置任何 Embedding provider」
		EmbeddingModel selected = registry.reloadAndProbe();

		assertThat(selected).isNull(); // 未选择模型不探活
		// 测试兜底第一个 provider/model 成功
		EmbeddingTestResult result = registry.testEmbedding(null, null, "你好");
		assertThat(result.dimensions()).isEqualTo(2);
		verify(modelA).embed("你好");
	}

	@Test
	@DisplayName("未选择模型时 testEmbedding 可显式指定任意 provider/model")
	void 未选择模型时指定组合测试() {
		when(settingsProvider.load()).thenReturn(settings(Map.of(PROVIDER_A, providerA(), PROVIDER_B, providerB())));
		stubSelected(null);
		registry.reloadAndProbe();

		EmbeddingTestResult result = registry.testEmbedding(PROVIDER_B, MODEL_B, "你好");

		assertThat(result.dimensions()).isEqualTo(2);
		verify(modelB).embed("你好");
	}

	@Test
	@DisplayName("memory.embeddingModel 已选择时 reloadAndProbe 探活该模型并返回")
	void 已选择模型时探活() {
		when(settingsProvider.load()).thenReturn(settings(Map.of(PROVIDER_A, providerA())));
		stubSelected(ModelSelector.of(PROVIDER_A, MODEL_A));

		EmbeddingModel selected = registry.reloadAndProbe();

		assertThat(selected).isSameAs(modelA);
		verify(modelA).embed("ping"); // 探活文本
		assertThat(registry.getSelectedEmbeddingModel()).isSameAs(modelA);
		assertThat(registry.currentSignature()).isEqualTo(PROVIDER_A + "|" + MODEL_A);
	}

	@Test
	@DisplayName("配置全删后 reloadAndProbe 清空实例，测试报未配置")
	void 清空配置后测试报未配置() {
		when(settingsProvider.load()).thenReturn(EmbeddingSettings.empty());
		registry.reloadAndProbe();

		assertThatThrownBy(() -> registry.testEmbedding(null, null, "你好")).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("未配置任何 Embedding provider");
	}

	@Test
	@DisplayName("memory.embeddingModel 引用不存在的模型时抛错且不替换引用")
	void 选择模型不存在时保留旧引用() {
		// 先加载一份有效配置
		when(settingsProvider.load()).thenReturn(settings(Map.of(PROVIDER_A, providerA())));
		stubSelected(ModelSelector.of(PROVIDER_A, MODEL_A));
		registry.reloadAndProbe();

		// 之后 memory.embeddingModel 指向不存在的模型 → reloadAndProbe 抛错，旧引用保留
		stubSelected(ModelSelector.of(PROVIDER_A, "not-exist"));
		assertThatThrownBy(() -> registry.reloadAndProbe()).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("memory.embeddingModel.model 不存在");

		assertThat(registry.currentSignature()).isEqualTo(PROVIDER_A + "|" + MODEL_A);
		assertThat(registry.getSelectedEmbeddingModel()).isSameAs(modelA);
	}

	// ==================== 工具方法 ====================

	/** 让 configHolder 持有 memory 段，embeddingModel 即当前选择（null 表示未选择） */
	private void stubSelected(ModelSelector selector) {
		ChatSettings.MemorySection memory = new ChatSettings.MemorySection(true, true, selector,
				MemoryStorageMode.VECTOR, null,
				new ChatSettings.MemorySection.VectorStoreSection(VectorStoreEngine.FILE, null, null), null, null, null,
				null, null);
		when(configHolder.current())
			.thenReturn(new BusinessConfigSnapshot(null, null, null, null, memory, null, List.of()));
	}

	/** 构造 EmbeddingSettings（仅 providers，无 defaultModel） */
	private EmbeddingSettings settings(Map<String, EmbeddingProviderDefinition> providers) {
		return new EmbeddingSettings(providers);
	}

	/** OpenAI 兼容 provider（阿里百炼默认端点） */
	private EmbeddingProviderDefinition providerA() {
		return provider("openai", "https://dashscope.aliyuncs.com/compatible-mode/v1", "test-key", MODEL_A);
	}

	/** Ollama 本地 provider */
	private EmbeddingProviderDefinition providerB() {
		return provider("ollama", "http://localhost:11434", null, MODEL_B);
	}

	private EmbeddingProviderDefinition provider(String type, String baseUrl, String apiKey, String modelKey) {
		return new EmbeddingProviderDefinition(type, baseUrl, apiKey, 30, Map.of(),
				Map.of(modelKey, modelDef(modelKey)));
	}

	/** 构造模型定义（params 仅 model 字段，factory mock 按对象 equals 匹配） */
	private EmbeddingModelDefinition modelDef(String modelKey) {
		return new EmbeddingModelDefinition(modelKey, Map.of("model", modelKey));
	}

	/** 固定向量的假模型：所有 embed 结果相同，维度 2 */
	private EmbeddingModel fixedModel(float a, float b) {
		EmbeddingModel model = mock(EmbeddingModel.class);
		float[] vec = { a, b };
		when(model.embed(any(String.class))).thenReturn(vec);
		return model;
	}

}
