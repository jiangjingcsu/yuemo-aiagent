package com.yuemo.ai.chat.infrastructure.memory.registry;

import java.time.Duration;

import com.yuemo.ai.chat.domain.model.configuration.EmbeddingModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.EmbeddingProviderDefinition;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.ollama.management.ModelManagementOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.stereotype.Component;

/**
 * Embedding Provider 工厂 — 根据 {@link EmbeddingProviderDefinition#type()} 创建对应的
 * {@link EmbeddingModel} 实例。
 * <p>
 * 新增 provider 类型只需在本工厂的 switch 中加 case + 对应构建逻辑，不改配置结构。
 * </p>
 * <p>
 * <b>type 语义</b>："openai" 走 OpenAI 兼容协议（baseUrl 可指向火山方舟/阿里百炼/OpenAI 官方/硅基流动等， 请求/响应结构与
 * OpenAI 一致）；"ollama" 走本地 Ollama 服务（无需 apiKey）。
 * </p>
 * <p>
 * 模型名/可选维度从 {@link EmbeddingModelDefinition#params()} 读取（key 约定：{@code model}、
 * {@code dimensions}），由 provider 内部解析。
 * </p>
 */
@Component
public class EmbeddingProviderFactory {

	/** params 中的模型名 key（openai/ollama 通用） */
	private static final String PARAM_MODEL = "model";

	/** params 中的可选维度 key（text-embedding-3 系列支持降维，ollama 也支持 dimensions） */
	private static final String PARAM_DIMENSIONS = "dimensions";

	/**
	 * 根据 provider 定义 + 模型定义创建 EmbeddingModel 实例。
	 * @param def provider 定义（type/baseUrl/apiKey/timeoutSeconds）
	 * @param modelDef 模型定义（displayName/params，params 取 model/dimensions）
	 * @return EmbeddingModel 实例
	 * @throws IllegalStateException 未知 type 或模型未配置 model 参数时
	 */
	public EmbeddingModel create(EmbeddingProviderDefinition def, EmbeddingModelDefinition modelDef) {
		String modelName = resolveModelName(modelDef);
		Integer dimensions = resolveDimensions(modelDef);
		return switch (def.type()) {
			case "openai" -> createOpenAi(def, modelName, dimensions);
			case "ollama" -> createOllama(def, modelName, dimensions);
			default -> throw new IllegalStateException("未知 Embedding provider 类型: " + def.type());
		};
	}

	/**
	 * OpenAI 兼容协议：OpenAiEmbeddingOptions 内联 baseUrl/apiKey/model/timeout，模型名作为请求 model
	 */
	private EmbeddingModel createOpenAi(EmbeddingProviderDefinition def, String modelName, Integer dimensions) {
		OpenAiEmbeddingOptions.Builder options = OpenAiEmbeddingOptions.builder()
			.baseUrl(def.effectiveBaseUrl())
			.apiKey(def.apiKey())
			.model(modelName)
			.timeout(Duration.ofSeconds(def.timeoutSecondsOrDefault()));
		if (dimensions != null) {
			options.dimensions(dimensions);
		}
		return OpenAiEmbeddingModel.builder()
			.options(options.build())
			.observationRegistry(ObservationRegistry.NOOP)
			.build();
	}

	/** Ollama 本地：OllamaApi + OllamaEmbeddingOptions（模型名作为请求 model） */
	private EmbeddingModel createOllama(EmbeddingProviderDefinition def, String modelName, Integer dimensions) {
		OllamaApi ollamaApi = OllamaApi.builder().baseUrl(def.effectiveBaseUrl()).build();
		OllamaEmbeddingOptions.Builder options = OllamaEmbeddingOptions.builder().model(modelName);
		if (dimensions != null) {
			options.dimensions(dimensions);
		}
		return OllamaEmbeddingModel.builder()
			.ollamaApi(ollamaApi)
			.options(options.build())
			.observationRegistry(ObservationRegistry.NOOP)
			.modelManagementOptions(ModelManagementOptions.defaults())
			.build();
	}

	/** 从模型 params 解析模型名（必填，缺失抛错） */
	private String resolveModelName(EmbeddingModelDefinition modelDef) {
		Object model = modelDef.param(PARAM_MODEL);
		if (model == null || model.toString().isBlank()) {
			throw new IllegalStateException("模型 " + modelDef.displayName() + " 未配置 model 参数");
		}
		return model.toString();
	}

	/** 从模型 params 解析可选维度（未配置返回 null） */
	private Integer resolveDimensions(EmbeddingModelDefinition modelDef) {
		Object dims = modelDef.param(PARAM_DIMENSIONS);
		return dims instanceof Number n ? n.intValue() : null;
	}

}
