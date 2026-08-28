package com.yuemo.ai.chat.interfaces.controller.core;

import java.util.List;

import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.Mockito.when;

/**
 * ModelController API 契约测试。
 * <p>
 * 验证 GET /api/models 接口的正向返回与异常处理。该接口聚合 applicationService.listModels() 与
 * applicationService.defaultModel()，按 provider 分组返回可用模型列表与默认模型。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：返回 200 + 含 provider 分组与 defaultModel 的完整响应</li>
 * <li>正向：无任何 provider 配置时返回 200 + 空 providers + null defaultModel</li>
 * <li>反向：listModels 抛 RuntimeException → 500 INTERNAL_ERROR</li>
 * <li>反向：defaultModel 抛 RuntimeException → 500 INTERNAL_ERROR</li>
 * </ul>
 * <p>
 * ponytail: interface 模块无 @SpringBootApplication 主类（主类在 starter 模块），@WebFluxTest 默认向上
 * 查找 @SpringBootConfiguration 会失败，故用 @ContextConfiguration 显式声明需要的 bean。
 * </p>
 */
@WebFluxTest(controllers = ModelController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { ModelController.class, GlobalExceptionHandler.class })
class ModelControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	SessionApplicationService applicationService;

	/** GET /api/models 应返回 200 + providers 分组与 defaultModel 完整结构 */
	@Test
	void should_return_models_with_providers_and_default() {
		List<ModelRegistry.ProviderModels> providers = List.of(
				new ModelRegistry.ProviderModels("openai", "OpenAI",
						List.of(new ModelRegistry.ModelInfo("gpt-4", "GPT-4", false, null),
								new ModelRegistry.ModelInfo("gpt-3.5-turbo", "GPT-3.5 Turbo", false, null))),
				new ModelRegistry.ProviderModels("anthropic", "Anthropic",
						List.of(new ModelRegistry.ModelInfo("claude-3-opus", "Claude 3 Opus", false, null))));
		ModelRegistry.DefaultModel defaultModel = new ModelRegistry.DefaultModel("openai", "OpenAI", "gpt-4", "GPT-4",
				false, null);
		when(applicationService.listModels()).thenReturn(providers);
		when(applicationService.defaultModel()).thenReturn(defaultModel);
		webClient.get()
			.uri("/api/models")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.providers")
			.isArray()
			.jsonPath("$.providers[0].provider")
			.isEqualTo("openai")
			.jsonPath("$.providers[0].providerName")
			.isEqualTo("OpenAI")
			.jsonPath("$.providers[0].models[0].model")
			.isEqualTo("gpt-4")
			.jsonPath("$.providers[0].models[0].displayName")
			.isEqualTo("GPT-4")
			.jsonPath("$.providers[0].models[1].model")
			.isEqualTo("gpt-3.5-turbo")
			.jsonPath("$.providers[1].provider")
			.isEqualTo("anthropic")
			.jsonPath("$.providers[1].models[0].model")
			.isEqualTo("claude-3-opus")
			.jsonPath("$.defaultModel.provider")
			.isEqualTo("openai")
			.jsonPath("$.defaultModel.model")
			.isEqualTo("gpt-4")
			.jsonPath("$.defaultModel.displayName")
			.isEqualTo("GPT-4");
	}

	/** GET /api/models 在无 provider 配置时应返回 200 + 空 providers + null defaultModel */
	@Test
	void should_return_empty_when_no_provider_configured() {
		when(applicationService.listModels()).thenReturn(List.of());
		when(applicationService.defaultModel()).thenReturn(null);
		webClient.get()
			.uri("/api/models")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.providers")
			.isArray()
			.jsonPath("$.providers")
			.isEmpty()
			.jsonPath("$.defaultModel")
			.isEqualTo(null);
	}

	/** listModels 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_list_models_throws_exception() {
		when(applicationService.listModels()).thenThrow(new RuntimeException("模型注册表加载失败"));
		webClient.get()
			.uri("/api/models")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

	/** defaultModel 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_default_model_throws_exception() {
		when(applicationService.listModels()).thenReturn(List.of());
		when(applicationService.defaultModel()).thenThrow(new RuntimeException("默认模型读取失败"));
		webClient.get()
			.uri("/api/models")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
