package com.yuemo.ai.chat.interfaces.controller;

import java.nio.file.Path;
import java.util.List;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.RuleDefinition;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RulesController API 契约测试。
 * <p>
 * 验证 GET /api/rules?workspaceId=&lt;id&gt; 的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：workspaceId 有效时返回 200 + 全局/项目级叠加规则；workspaceId 缺省时返回 200 + 仅全局级规则</li>
 * <li>反向：IllegalArgumentException（workspaceId 不存在）→ 400
 * BAD_REQUEST；RuntimeException（未知异常）→ 500 INTERNAL_ERROR</li>
 * </ul>
 */
@WebFluxTest(controllers = RulesController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { RulesController.class, GlobalExceptionHandler.class })
class RulesControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** GET /api/rules?workspaceId=proj-1 应返回 200 + 全局级和项目级规则（顺序：全局在前，项目在后） */
	@Test
	void should_return_200_with_global_and_project_rules_when_workspaceId_valid() {
		List<RuleDefinition> rules = List.of(
				RuleDefinition.of(ResourceScope.GLOBAL, "coding-style", "全局编码规范", ConfigSource.YUEMO,
						Path.of("/tmp/rules/coding-style.md")),
				RuleDefinition.of(ResourceScope.PROJECT, "project-convention", "项目约定", ConfigSource.YUEMO,
						Path.of("/tmp/proj/rules/project-convention.md")));
		when(service.listRules(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"))).thenReturn(rules);
		webClient.get()
			.uri("/api/rules?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.rules[0].scope")
			.isEqualTo("global")
			.jsonPath("$.rules[0].name")
			.isEqualTo("coding-style")
			.jsonPath("$.rules[0].content")
			.isEqualTo("全局编码规范")
			.jsonPath("$.rules[1].scope")
			.isEqualTo("project")
			.jsonPath("$.rules[1].name")
			.isEqualTo("project-convention")
			.jsonPath("$.rules[1].content")
			.isEqualTo("项目约定");
		verify(service).listRules(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
	}

	/**
	 * GET /api/rules（不传 workspaceId）应返回 200 + 仅全局级规则。
	 * <p>
	 * service 收到 null（@RequestParam(required=false) 缺省时 Spring 传 null）， 走
	 * resolveWorkspaceOrThrow 的 null 分支返回 null，port 仅返回全局级规则，不抛异常。
	 * </p>
	 */
	@Test
	void should_return_200_with_only_global_rules_when_workspaceId_missing() {
		List<RuleDefinition> rules = List.of(RuleDefinition.of(ResourceScope.GLOBAL, "coding-style", "全局编码规范",
				ConfigSource.YUEMO, Path.of("/tmp/rules/coding-style.md")));
		when(service.listRules(isNull())).thenReturn(rules);
		webClient.get()
			.uri("/api/rules")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.rules.length()")
			.isEqualTo(1)
			.jsonPath("$.rules[0].scope")
			.isEqualTo("global")
			.jsonPath("$.rules[0].name")
			.isEqualTo("coding-style")
			.jsonPath("$.rules[0].content")
			.isEqualTo("全局编码规范");
		verify(service).listRules(isNull());
	}

	/** service 抛 IllegalArgumentException（workspaceId 不存在）应返回 400 + code=BAD_REQUEST */
	@Test
	void should_return_400_when_workspaceId_not_found() {
		when(service.listRules(WorkspaceId.of("00000000-0000-0000-0000-000000000000")))
			.thenThrow(new IllegalArgumentException("未找到 workspaceId 对应的已注册工作区: 00000000-0000-0000-0000-000000000000"));
		webClient.get()
			.uri("/api/rules?workspaceId=00000000-0000-0000-0000-000000000000")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request")
			.jsonPath("$.message")
			.isEqualTo("请求参数错误: 未找到 workspaceId 对应的已注册工作区: 00000000-0000-0000-0000-000000000000");
	}

	/** service 抛 RuntimeException（未知异常）应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.listRules(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new RuntimeException("磁盘 IO 异常"));
		webClient.get()
			.uri("/api/rules?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
