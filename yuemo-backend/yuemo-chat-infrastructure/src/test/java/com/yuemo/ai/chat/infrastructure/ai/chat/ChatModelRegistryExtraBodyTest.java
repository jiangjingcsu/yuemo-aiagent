package com.yuemo.ai.chat.infrastructure.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ModelDefinition;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings.ProviderDefinition;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.infrastructure.ai.chat.model.YuemoOpenAiChatModel;

/**
 * ChatModelRegistry extraBody 注入链路单元测试。
 * <p>
 * 验证 settings.json 中 models[].extraBody 配置能正确传递到 OpenAiChatOptions.extraBody， 进而由 Spring
 * AI 写入 HTTP 请求体顶层字段（如 Agnes 的 chat_template_kwargs.enable_thinking）。
 * </p>
 * <p>
 * 验证链路：ModelDefinition.extraBody → ChatModelRegistry.createOpenAiChatModel →
 * YuemoOpenAiChatModel.getOptions().getExtraBody()。
 * </p>
 */
class ChatModelRegistryExtraBodyTest {

	@Test
	void should_inject_extraBody_into_openai_chat_options() {
		// 构造含 extraBody 的 settings（模拟 settings.json 中 Agnes Thinking 模式配置）
		Map<String, Object> extraBody = Map.of("chat_template_kwargs", Map.of("enable_thinking", true));
		ModelDefinition modelDef = new ModelDefinition("agnes-2.5-flash", null, 0.6, false, null, null, null, extraBody,
				null, false);
		ProviderDefinition providerDef = new ProviderDefinition("https://api.agnes-ai.cn/v1", "test-key", "openai",
				List.of(modelDef));
		ChatSettings settings = new ChatSettings(new ChatSettings.ChatModels(null, null, Map.of("agnes", providerDef)),
				null, List.of(), null, null, null, null, null);

		// mock ChatSettingsLoader 返回含 extraBody 的 settings
		ChatSettingsLoader loader = mock(ChatSettingsLoader.class);
		when(loader.load()).thenReturn(settings);

		// mock LlmHttpTrafficConfig（customize 内部短路，不注入拦截器）
		LlmHttpTrafficConfig trafficConfig = mock(LlmHttpTrafficConfig.class);

		// mock BusinessConfigPort（ChatModelRegistry.createOpenAiChatModel 读取 llmHttp
		// 超时配置）
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		ChatSettings.ChatSection chatSection = new ChatSettings.ChatSection(null, null, null, null, null, null, null,
				null, null, null, null, null, null, null);
		BusinessConfigSnapshot snapshot = new BusinessConfigSnapshot(chatSection, null, null, null, null, null,
				List.of());
		when(configPort.current()).thenReturn(snapshot);

		// 构造 ChatModelRegistry（openAiHttpClientCustomizers 传空列表）
		ChatModelRegistry registry = new ChatModelRegistry(loader, List.of(), trafficConfig, configPort);

		// 取出预构建的 ChatModel
		ChatModel model = registry.getModel(ModelSelector.of("agnes", "agnes-2.5-flash"));

		// 验证：options 中 extraBody 包含 chat_template_kwargs
		assertThat(model).isInstanceOf(YuemoOpenAiChatModel.class);
		OpenAiChatOptions options = ((YuemoOpenAiChatModel) model).getOptions();
		assertThat(options.getExtraBody()).containsKey("chat_template_kwargs");

		// 验证嵌套结构：chat_template_kwargs.enable_thinking = true
		Object chatTemplateKwargs = options.getExtraBody().get("chat_template_kwargs");
		assertThat(chatTemplateKwargs).isInstanceOf(Map.class);
		@SuppressWarnings("unchecked")
		Map<String, Object> nested = (Map<String, Object>) chatTemplateKwargs;
		assertThat(nested).containsEntry("enable_thinking", true);
	}

	@Test
	void should_not_inject_extraBody_when_null_or_empty() {
		// extraBody 为 null 的模型（兼容现有 settings.json 未配置 extraBody 的场景）
		ModelDefinition modelDefNoExtra = new ModelDefinition("agnes-2.0-flash", null, null, false, null, null, null,
				null, null, false);
		ProviderDefinition providerDef = new ProviderDefinition("https://api.agnes-ai.cn/v1", "test-key", "openai",
				List.of(modelDefNoExtra));
		ChatSettings settings = new ChatSettings(new ChatSettings.ChatModels(null, null, Map.of("agnes", providerDef)),
				null, List.of(), null, null, null, null, null);

		ChatSettingsLoader loader = mock(ChatSettingsLoader.class);
		when(loader.load()).thenReturn(settings);
		LlmHttpTrafficConfig trafficConfig = mock(LlmHttpTrafficConfig.class);

		// mock BusinessConfigPort（ChatModelRegistry.createOpenAiChatModel 读取 llmHttp
		// 超时配置）
		BusinessConfigPort configPort = mock(BusinessConfigPort.class);
		ChatSettings.ChatSection chatSection = new ChatSettings.ChatSection(null, null, null, null, null, null, null,
				null, null, null, null, null, null, null);
		BusinessConfigSnapshot snapshot = new BusinessConfigSnapshot(chatSection, null, null, null, null, null,
				List.of());
		when(configPort.current()).thenReturn(snapshot);

		ChatModelRegistry registry = new ChatModelRegistry(loader, List.of(), trafficConfig, configPort);

		ChatModel model = registry.getModel(ModelSelector.of("agnes", "agnes-2.0-flash"));
		OpenAiChatOptions options = ((YuemoOpenAiChatModel) model).getOptions();

		// extraBody 为 null 时 options.getExtraBody() 也为 null（未注入）
		assertThat(options.getExtraBody()).isNull();
	}

}
