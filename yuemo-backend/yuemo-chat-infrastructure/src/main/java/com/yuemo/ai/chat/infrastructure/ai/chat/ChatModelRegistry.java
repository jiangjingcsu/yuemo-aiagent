package com.yuemo.ai.chat.infrastructure.ai.chat;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import com.yuemo.ai.chat.infrastructure.ai.chat.model.YuemoOpenAiChatModel;
import com.yuemo.ai.chat.infrastructure.ai.chat.model.YuemoVolcanoChatModel;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ProviderDefinition;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import lombok.extern.slf4j.Slf4j;

/**
 * ChatModel 注册中心（预构建 + 缓存 + reload）。
 * <p>
 * 启动时遍历 {@link ChatSettings} 所有 provider×model 预构建 ChatModel，缓存到 {@code Map<ModelSelector, ChatModel>}。
 * 使用时按 {@link ModelSelector} 直接取，无需每次新建。配置变更后调用 {@link #reload()} 重新读取 settings.json 并重建。
 * </p>
 * <p>
 * apiKey 缺失的 OpenAI 兼容 provider 跳过预构建（记 WARN 日志），保持"不阻止启动"的设计意图；
 * 用户补齐 settings.json 后调用 reload 即可加载。
 * </p>
 * @formatter:off
 * ```mermaid
 * flowchart TD
 *     A["构造时"] --> B["settingsLoader.load()"]
 *     B --> C["遍历 providers × models"]
 *     C --> D{"apiFormat?"}
 *     D -- ollama --> E["OllamaApi + OllamaChatModel"]
 *     D -- openai --> F{"apiKey 已配置?"}
 *     D -- anthropic/其他 --> G["WARN 跳过"]
 *     F -- 否 --> G
 *     F -- 是 --> H["YuemoOpenAiChatModel"]
 *     E --> I["存入 Map"]
 *     H --> I
 *     G --> C
 *     I --> C
 *     I --> J["volatile 替换"]
 * ```
 * @formatter:on
 */
@Slf4j
@Component
public class ChatModelRegistry {

	private final ChatSettingsLoader settingsLoader;

	/** 业务配置端口：读取合并后的 LLM HTTP 超时配置（yml 默认 + settings.json 覆盖） */
	private final BusinessConfigPort configPort;

	/**
	 * OpenAI HTTP 客户端定制器列表（由 Spring 自动收集所有 {@link OpenAiHttpClientBuilderCustomizer}
	 * bean）。 用于注入 OkHttp 拦截器（如 {@link LlmHttpTrafficConfig} 的 LLM 流量审计拦截器）。
	 */
	private final List<OpenAiHttpClientBuilderCustomizer> openAiHttpClientCustomizers;

	/**
	 * LLM HTTP 流量审计配置：用于在构建 Ollama 的 RestClient/WebClient 时注入流量审计拦截器。
	 *
	 * <p>
	 * 6.0 不引入 {@code RestClientCustomizer}/{@code WebClientCustomizer} bean 方案（Spring
	 * Boot 4.1 已拆模块），改为构建 OllamaApi 时手工调用
	 * {@link LlmHttpTrafficConfig#customize(RestClient.Builder)} 和
	 * {@link LlmHttpTrafficConfig#customize(WebClient.Builder)}。 {@code enabled=false} 时
	 * {@code customize} 方法内部短路返回，零开销。
	 * </p>
	 */
	private final LlmHttpTrafficConfig llmHttpTrafficConfig;

	/** 当前配置快照（volatile 保证可见性，reload 后原子替换） */
	private volatile ChatSettings currentSettings;

	/** 预构建的 ChatModel 缓存：ModelSelector → ChatModel（volatile 保证可见性，指向不可变 Map） */
	private volatile Map<ModelSelector, ChatModel> models;

	public ChatModelRegistry(ChatSettingsLoader settingsLoader,
			List<OpenAiHttpClientBuilderCustomizer> openAiHttpClientCustomizers,
			LlmHttpTrafficConfig llmHttpTrafficConfig, BusinessConfigPort configPort) {
		this.settingsLoader = settingsLoader;
		this.openAiHttpClientCustomizers = openAiHttpClientCustomizers;
		this.llmHttpTrafficConfig = llmHttpTrafficConfig;
		this.configPort = configPort;
		this.currentSettings = settingsLoader.load();
		this.models = buildModels(this.currentSettings);
		log.info("[CHAT-MODEL] 预构建完成，共 {} 个 ChatModel", this.models.size());
	}

	/** 获取当前配置快照（reload 后同步更新，供 YuemoModelRegistryAdapter 等读取最新配置） */
	public ChatSettings currentSettings() {
		return currentSettings;
	}

	/**
	 * 按 selector 获取 ChatModel。
	 * @param selector 模型选择（provider + model），可为 null 时使用 settings.defaultModel
	 * @return ChatModel 实例
	 * @throws IllegalStateException selector 对应的模型未预构建（可能因 apiKey 缺失被跳过），或 selector 为
	 * null 且未配置 defaultModel
	 */
	public ChatModel getModel(ModelSelector selector) {
		ModelSelector resolved = resolveSelector(selector);
		ChatModel model = models.get(resolved);
		if (model == null) {
			throw new IllegalStateException(
					"模型未预构建或不存在: " + resolved + "，可能因 apiKey 缺失被跳过，请检查 settings.json 后调用 reload");
		}
		return model;
	}

	/**
	 * 解析 selector 为具体的 ModelSelector（null 时回退到 settings.defaultModel）。
	 * <p>
	 * 供 {@link ChatClientRegistry} 复用相同的 null 兜底逻辑，确保两端解析一致。 defaultModel 为 null 时抛
	 * {@link IllegalStateException}（未选择默认模型，属于软件配置错误）。
	 * </p>
	 */
	public ModelSelector resolveSelector(ModelSelector selector) {
		if (selector != null) {
			return selector;
		}
		ChatSettings.ChatModels cm = currentSettings.chatModels();
		ModelSelector defaultModel = cm != null ? cm.defaultModel() : null;
		if (defaultModel == null) {
			throw new IllegalStateException("未配置默认模型(defaultModel)，请在 InputBar 中选择模型后再发送消息");
		}
		return defaultModel;
	}

	/** 返回所有已预构建的 ModelSelector 集合（供 ChatClientRegistry 遍历构建） */
	public Set<ModelSelector> listSelectors() {
		return models.keySet();
	}

	/**
	 * 按模型名跨所有 provider 查找首个匹配的 ModelSelector。
	 * <p>
	 * 供 Agent 模型名解析使用：遍历已预构建的模型，返回首个 model 名匹配的 selector。 找不到返回 empty，由调用方回退到主聊天模型。
	 * </p>
	 * <p>
	 * ponytail 天花板：多个 provider 存在同名 model 时取首个（按 settings.json 中 provider 声明顺序）。
	 * 日后若需消歧，可扩展 agent model 字段为 provider:model 显式指定。
	 * </p>
	 * @param modelName 模型名（纯名，不含 provider）
	 * @return 匹配的 ModelSelector；未找到返回 empty
	 */
	public Optional<ModelSelector> findByModelName(String modelName) {
		if (modelName == null || modelName.isBlank()) {
			return Optional.empty();
		}
		return models.keySet().stream().filter(selector -> modelName.equals(selector.model())).findFirst();
	}

	/**
	 * 重新读取 settings.json 并重建所有 ChatModel。
	 * <p>
	 * 原子替换 volatile 引用，不影响进行中的流（旧实例继续用，完成后 GC）。
	 * </p>
	 */
	public void reload() {
		ChatSettings newSettings = settingsLoader.load();
		Map<ModelSelector, ChatModel> newModels = buildModels(newSettings);
		this.currentSettings = newSettings;
		this.models = newModels;
		log.info("[CHAT-MODEL] reload 完成，共 {} 个 ChatModel", newModels.size());
	}

	// ============ 私有方法 ============

	/** 遍历 settings 所有 provider×model 预构建 ChatModel */
	private Map<ModelSelector, ChatModel> buildModels(ChatSettings settings) {
		Map<ModelSelector, ChatModel> result = new LinkedHashMap<>();
		if (settings.chatModels() == null) {
			return Map.of();
		}
		for (Map.Entry<String, ProviderDefinition> entry : settings.chatModels().providers().entrySet()) {
			String providerName = entry.getKey();
			ProviderDefinition def = entry.getValue();
			for (ModelDefinition modelDef : def.models()) {
				ModelSelector key = ModelSelector.of(providerName, modelDef.model());
				try {
					// 按 apiFormat 分发到对应协议的 ChatModel 构建器
					// ponytail: apiFormat 字符串而非枚举（CLAUDE.md 第 6 条，协议家族属配置驱动分类）；
					// Loader 已保证 apiFormat 非 null（老配置按 providerName 推断），这里 switch 直接用字面量
					ChatModel model = switch (def.apiFormat()) {
						case "ollama" -> createOllamaChatModel(def, modelDef);
						case "openai" -> createOpenAiChatModel(providerName, def, modelDef);
						case "volcano" -> createVolcanoChatModel(providerName, def, modelDef);
						case "anthropic" ->
							throw new IllegalStateException("Anthropic 协议暂未支持（apiFormat=anthropic），请改用 openai 兼容代理");
						default -> throw new IllegalStateException(
								"未知协议: " + def.apiFormat() + "（支持: openai/volcano/ollama/anthropic）");
					};
					result.put(key, model);
				}
				catch (IllegalStateException e) {
					// apiKey 缺失/协议暂未支持等可恢复错误：跳过，记 WARN（不阻止启动）
					log.warn("[CHAT-MODEL] 跳过预构建 {}: {}", key, e.getMessage());
				}
			}
		}
		return Map.copyOf(result);
	}

	private ChatModel createOllamaChatModel(ProviderDefinition def, ModelDefinition modelDef) {
		// 用静态 builder 构建 RestClient/WebClient，并显式调用 LlmHttpTrafficConfig.customize 注入拦截器。
		// 6.0 不引入 RestClientCustomizer/WebClientCustomizer bean 方案（Spring Boot 4.1 已拆模块），
		// 故不走 Spring Boot 自动配置的 builder bean，由 LlmHttpTrafficConfig 显式注入审计拦截器。
		// enabled=false 时 customize 内部短路返回，零开销。
		RestClient.Builder restClientBuilder = RestClient.builder();
		llmHttpTrafficConfig.customize(restClientBuilder);
		WebClient.Builder webClientBuilder = WebClient.builder();
		llmHttpTrafficConfig.customize(webClientBuilder);
		OllamaApi ollamaApi = OllamaApi.builder()
			.baseUrl(def.baseUrl())
			.restClientBuilder(restClientBuilder)
			.webClientBuilder(webClientBuilder)
			.build();
		OllamaChatOptions.Builder optionsBuilder = OllamaChatOptions.builder().model(modelDef.model());
		if (modelDef.temperature() != null) {
			optionsBuilder.temperature(modelDef.temperature());
		}
		// Ollama 的 maxTokens 对应 numPredict；用户未设置时不传，走 Ollama 模型默认行为
		if (modelDef.maxTokens() != null) {
			optionsBuilder.numPredict(modelDef.maxTokens());
		}
		return OllamaChatModel.builder().ollamaApi(ollamaApi).options(optionsBuilder.build()).build();
	}

	private ChatModel createOpenAiChatModel(String providerName, ProviderDefinition def, ModelDefinition modelDef) {
		requireApiKey(providerName, def);
		// 使用 YuemoOpenAiChatModel（Spring AI OpenAiChatModel 的 fork）：
		// 修复了 chunkToChatCompletion 未透传 delta._additionalProperties 的 BUG，
		// 使流式路径下 reasoning_content 能正确走 metadata 通道（详见 YuemoOpenAiChatModel 修复注释）。
		return YuemoOpenAiChatModel.builder()
			.options(buildOpenAiChatOptions(def, modelDef))
			.httpClientBuilderCustomizers(openAiHttpClientCustomizers)
			.build();
	}

	/**
	 * 火山引擎专用 ChatModel（apiFormat=volcano）。
	 * <p>
	 * 火山引擎流式端点多工具调用续写 chunk 携带空字符串 id（与 OpenAI 缺省 id 不一致），需用
	 * {@link YuemoVolcanoChatModel} 覆写合并判定，避免产生空 id 畸形 ToolCall 导致
	 * {@code ToolCallId.of("")} 抛「工具调用 ID 不能为空」。OpenAI/官方 DeepSeek 无此问题，仍走
	 * {@link #createOpenAiChatModel}。
	 * </p>
	 */
	private ChatModel createVolcanoChatModel(String providerName, ProviderDefinition def, ModelDefinition modelDef) {
		requireApiKey(providerName, def);
		return YuemoVolcanoChatModel.builder()
			.options(buildOpenAiChatOptions(def, modelDef))
			.httpClientBuilderCustomizers(openAiHttpClientCustomizers)
			.build();
	}

	/** 校验 provider 已配置 apiKey，缺失时快速失败（对齐 createOpenAiChatModel 既有行为） */
	private void requireApiKey(String providerName, ProviderDefinition def) {
		if (!def.hasApiKey()) {
			throw new IllegalStateException(
					"provider " + providerName + " 未配置 apiKey，请在 ~/.yuemoagent/settings.json 中补充");
		}
	}

	/** 构建 OpenAI 兼容协议（openai/volcano）共用的 {@link OpenAiChatOptions} */
	private OpenAiChatOptions buildOpenAiChatOptions(ProviderDefinition def, ModelDefinition modelDef) {
		// per-request timeout：作为 OpenAiChatOptions 的 timeout，覆盖 Spring AI 默认的 60 秒。
		// 该值会在 SpringAiOpenAiHttpClient.newCall() 中覆盖 OkHttpClient
		// 的全部超时项（connect/read/write/call）。
		var llmHttp = configPort.current().chat().llmHttp();
		long callTimeoutSeconds = llmHttp != null && llmHttp.callTimeoutSeconds() != null ? llmHttp.callTimeoutSeconds()
				: 900L;
		// maxTokens 默认 32000：覆盖 Agnes 服务端默认 4096，避免 finish_reason=length 截断产生残缺 tool call
		// 预留 1536 token 余量（Agnes 上限 65536），防止服务端边界计数差异导致截断
		// （详见 YuemoOpenAiChatModel 截断问题分析）。用户可在 settings.json 中按模型显式覆盖
		int maxTokens = modelDef.maxTokens() != null ? modelDef.maxTokens() : 32000;
		OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder()
			.baseUrl(def.baseUrl())
			.model(modelDef.model())
			.apiKey(def.apiKey())
			// 关闭 OpenAI SDK 内置重试：由 LlmRetryStreamAdvisor 在 advisor 层统一做错误分类 + 指数退避重试，
			// 避免 SDK 与 advisor 双重重试（SDK 重试只对请求未开始的错误有效，且不感知业务语义）
			.maxRetries(0)
			.maxTokens(maxTokens)
			.timeout(Duration.ofSeconds(callTimeoutSeconds));
		// reasoningEffort 仅对 OpenAI 推理系列模型生效，普通聊天模型不识别该参数。
		// 由配置驱动（ModelDefinition.reasoningEffort），未配置（null）时完全不发送，避免非推理模型报错。
		if (modelDef.reasoningEffort() != null) {
			optionsBuilder.reasoningEffort(modelDef.reasoningEffort());
		}
		if (modelDef.temperature() != null) {
			optionsBuilder.temperature(modelDef.temperature());
		}
		// 注入 provider 专属扩展参数到 HTTP 请求体顶层（如 Agnes 的 chat_template_kwargs.enable_thinking）
		if (modelDef.extraBody() != null && !modelDef.extraBody().isEmpty()) {
			optionsBuilder.extraBody(modelDef.extraBody());
		}
		return optionsBuilder.build();
	}

}
