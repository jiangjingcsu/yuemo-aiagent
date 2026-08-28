package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * HealthController API 契约测试样板。
 * <p>
 * 验证 GET /health 接口返回 up 状态。该 Controller 无 Service 依赖，是所有 Controller 中最简单的，
 * 适合作为脚手架验证基线。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：默认请求返回 200 + status=up</li>
 * </ul>
 * <p>
 * ponytail: interface 模块无 @SpringBootApplication 主类（主类在 starter 模块），@WebFluxTest 默认向上
 * 查找 @SpringBootConfiguration 会失败，故用 @ContextConfiguration 显式声明需要的 bean。
 * </p>
 */
@WebFluxTest(controllers = HealthController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { HealthController.class, GlobalExceptionHandler.class })
class HealthControllerTest {

	@Autowired
	WebTestClient webClient;

	/** GET /health 应返回 200 + status=up */
	@Test
	void should_return_up_status() {
		webClient.get()
			.uri("/health")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.status")
			.isEqualTo("up");
	}

}
