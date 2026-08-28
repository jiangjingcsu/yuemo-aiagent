package com.yuemo.ai.chat.interfaces.controller;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * ReloadController API 契约测试。
 * <p>
 * 验证 6 个 reload 端点（models/agents/skills/tools/rules/yuemo-md）的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：6 个接口各 1 个，验证 200 + success=true + resource 字段对应</li>
 * <li>反向：IllegalArgumentException → 400；RuntimeException → 500（仅在 reloadModels 上验证，其他 5
 * 个走相同代码路径，不重复）</li>
 * </ul>
 * <p>
 * ponytail: 6 个 reload 接口逻辑完全相同（仅 resource 名不同），反向用例只测 1 个接口避免冗余 18 个测试。
 * </p>
 */
@WebFluxTest(controllers = ReloadController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { ReloadController.class, GlobalExceptionHandler.class })
class ReloadControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** POST /api/admin/reload/models 应返回 200 + resource=models */
	@Test
	void should_reload_models() {
		doNothing().when(service).reloadModels();
		webClient.post()
			.uri("/api/admin/reload/models")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("models");
		verify(service).reloadModels();
	}

	/** POST /api/admin/reload/agents 应返回 200 + resource=agents */
	@Test
	void should_reload_agents() {
		doNothing().when(service).reloadAgents();
		webClient.post()
			.uri("/api/admin/reload/agents")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("agents");
		verify(service).reloadAgents();
	}

	/** POST /api/admin/reload/skills 应返回 200 + resource=skills */
	@Test
	void should_reload_skills() {
		doNothing().when(service).reloadSkills();
		webClient.post()
			.uri("/api/admin/reload/skills")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("skills");
		verify(service).reloadSkills();
	}

	/** POST /api/admin/reload/tools 应返回 200 + resource=tools */
	@Test
	void should_reload_tools() {
		doNothing().when(service).reloadTools();
		webClient.post()
			.uri("/api/admin/reload/tools")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("tools");
		verify(service).reloadTools();
	}

	/** POST /api/admin/reload/rules 应返回 200 + resource=rules */
	@Test
	void should_reload_rules() {
		doNothing().when(service).reloadRules();
		webClient.post()
			.uri("/api/admin/reload/rules")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("rules");
		verify(service).reloadRules();
	}

	/** POST /api/admin/reload/yuemo-md 应返回 200 + resource=yuemo-md */
	@Test
	void should_reload_yuemo_md() {
		doNothing().when(service).reloadYuemoMd();
		webClient.post()
			.uri("/api/admin/reload/yuemo-md")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.success")
			.isEqualTo(true)
			.jsonPath("$.resource")
			.isEqualTo("yuemo-md");
		verify(service).reloadYuemoMd();
	}

	/**
	 * service 抛 IllegalArgumentException 应返回 400 + code=BAD_REQUEST（其他 5 个接口走相同路径不重复测）
	 */
	@Test
	void should_return_400_when_service_throws_illegal_argument() {
		doThrow(new IllegalArgumentException("配置文件解析失败")).when(service).reloadModels();
		webClient.post()
			.uri("/api/admin/reload/models")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request")
			.jsonPath("$.message")
			.isEqualTo("请求参数错误: 配置文件解析失败");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		doThrow(new RuntimeException("磁盘 IO 异常")).when(service).reloadModels();
		webClient.post()
			.uri("/api/admin/reload/models")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
