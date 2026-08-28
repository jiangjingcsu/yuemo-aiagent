package com.yuemo.ai.chat.interfaces.controller;

import java.nio.file.Path;
import java.util.List;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.skill.SkillDefinition;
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
import static org.mockito.Mockito.when;

/**
 * SkillController API 契约测试。
 * <p>
 * 验证 GET /api/skills?workspaceId= 的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：workspaceId 有效时返回 200 + SkillResponse 含项目级 Skill</li>
 * <li>正向：workspaceId 缺省 / 空字符串时返回 200 + 仅内置+全局级 Skill</li>
 * <li>反向：service 抛 IllegalArgumentException（workspaceId 不存在）→ 400 BAD_REQUEST</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR</li>
 * </ul>
 */
@WebFluxTest(controllers = SkillController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { SkillController.class, GlobalExceptionHandler.class })
class SkillControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** GET /api/skills?workspaceId=ws-1 应返回 200 + skills 列表（含项目级 Skill） */
	@Test
	void should_return_200_with_skills_when_workspace_id_valid() {
		SkillDefinition embedded = SkillDefinition.of("code-review", "代码审查", null, ResourceScope.EMBEDDED,
				ConfigSource.YUEMO, List.of(), List.of(), "");
		SkillDefinition project = SkillDefinition.of("custom-flow", "自定义流程", Path.of("/tmp/skills/custom-flow"),
				ResourceScope.PROJECT, ConfigSource.YUEMO, List.of("arg1"), List.of("bash"), "");
		when(service.listSkills(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(List.of(embedded, project));

		webClient.get()
			.uri("/api/skills?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.skills")
			.isArray()
			.jsonPath("$.skills[0].name")
			.isEqualTo("code-review")
			.jsonPath("$.skills[0].source")
			.isEqualTo("embedded")
			.jsonPath("$.skills[1].name")
			.isEqualTo("custom-flow")
			.jsonPath("$.skills[1].source")
			.isEqualTo("project")
			.jsonPath("$.skills[1].argumentNames[0]")
			.isEqualTo("arg1");
	}

	/** GET /api/skills（不传 workspaceId）应返回 200 + 仅内置+全局级 Skill */
	@Test
	void should_return_200_with_embedded_only_when_workspace_id_absent() {
		SkillDefinition embedded = SkillDefinition.of("code-review", "代码审查", null, ResourceScope.EMBEDDED,
				ConfigSource.YUEMO, List.of(), List.of(), "");
		when(service.listSkills(isNull())).thenReturn(List.of(embedded));

		webClient.get()
			.uri("/api/skills")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.skills")
			.isArray()
			.jsonPath("$.skills[0].name")
			.isEqualTo("code-review")
			.jsonPath("$.skills[0].source")
			.isEqualTo("embedded");
	}

	/** GET /api/skills?workspaceId=（空字符串）应返回 200 + 仅内置+全局级 Skill */
	@Test
	void should_return_200_with_embedded_only_when_workspace_id_blank() {
		SkillDefinition embedded = SkillDefinition.of("code-review", "代码审查", null, ResourceScope.EMBEDDED,
				ConfigSource.YUEMO, List.of(), List.of(), "");
		when(service.listSkills(isNull())).thenReturn(List.of(embedded));

		webClient.get()
			.uri("/api/skills?workspaceId=")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.skills")
			.isArray()
			.jsonPath("$.skills[0].name")
			.isEqualTo("code-review");
	}

	/** service 抛 IllegalArgumentException（workspaceId 不存在）应返回 400 + code=BAD_REQUEST */
	@Test
	void should_return_400_when_workspace_id_not_found() {
		when(service.listSkills(WorkspaceId.of("00000000-0000-0000-0000-000000000000")))
			.thenThrow(new IllegalArgumentException("未找到 workspaceId 对应的已注册工作区: 00000000-0000-0000-0000-000000000000"));

		webClient.get()
			.uri("/api/skills?workspaceId=00000000-0000-0000-0000-000000000000")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request")
			.jsonPath("$.message")
			.isEqualTo("请求参数错误: 未找到 workspaceId 对应的已注册工作区: 00000000-0000-0000-0000-000000000000");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.listSkills(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new RuntimeException("磁盘 IO 异常"));

		webClient.get()
			.uri("/api/skills?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
