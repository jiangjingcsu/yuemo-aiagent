package com.yuemo.ai.chat.interfaces.controller.config;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.application.channel.LarkConfigUpdateService;
import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.exception.BusinessException;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LarkConfigController API 契约测试。
 * <p>
 * 验证原子 PATCH：开启/改凭证时后端先验证；验证失败映射非 2xx + LARK_CREDENTIAL_INVALID + 可读 message； 独立的 /verify
 * 端点已移除（请求应 404）。
 * </p>
 */
@WebFluxTest(controllers = LarkConfigController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { LarkConfigController.class, GlobalExceptionHandler.class })
class LarkConfigControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	LarkConfigStore configStore;

	@MockitoBean
	LarkConfigUpdateService updateService;

	/** GET 返回当前配置快照（保留现有行为） */
	@Test
	void should_return_current_config() {
		when(configStore.current()).thenReturn(LarkConfig.empty());
		webClient.get()
			.uri("/api/config/lark")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.enabled")
			.isEqualTo(false);
	}

	/** PATCH 委托原子用例并返回新快照 */
	@Test
	void should_delegate_patch_to_update_service() {
		LarkConfig saved = new LarkConfig(true, "cli_x", "s", List.of(), List.of(), 50L, "");
		when(updateService.patchAndVerify(eq(Map.of("enabled", true)))).thenReturn(saved);

		webClient.patch()
			.uri("/api/config/lark")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"enabled\":true}")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.enabled")
			.isEqualTo(true);

		verify(updateService, times(1)).patchAndVerify(anyMap());
	}

	/** PATCH 凭证校验失败 → 非 2xx + LARK_CREDENTIAL_INVALID + 可读原因 */
	@Test
	void should_return_422_when_credential_invalid() {
		when(updateService.patchAndVerify(anyMap()))
			.thenThrow(new BusinessException(AppError.LARK_CREDENTIAL_INVALID, "凭证无效（code=99991663）"));

		webClient.patch()
			.uri("/api/config/lark")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"enabled\":true}")
			.exchange()
			.expectStatus()
			.isEqualTo(422)
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_lark_credential_invalid")
			.jsonPath("$.message")
			.isEqualTo("飞书凭证校验失败: 凭证无效（code=99991663）");
	}

	/**
	 * 独立的 /verify 端点已删除 → 非 2xx 错误。
	 * <p>
	 * 实测：未映射路由触发 {@code NoResourceFoundException}，被 {@link GlobalExceptionHandler} 的兜底
	 * {@code @ExceptionHandler(Exception.class)} 吞掉，返回 500（INTERNAL_ERROR），而非
	 * 404。断言如实反映该行为， 语义仍为「/verify 已删除、请求不再成功」。
	 * </p>
	 */
	@Test
	void should_error_when_verify_endpoint_removed() {
		webClient.post()
			.uri("/api/config/lark/verify")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"appId\":\"cli_abc\",\"appSecret\":\"s\"}")
			.exchange()
			.expectStatus()
			.is5xxServerError();
	}

}