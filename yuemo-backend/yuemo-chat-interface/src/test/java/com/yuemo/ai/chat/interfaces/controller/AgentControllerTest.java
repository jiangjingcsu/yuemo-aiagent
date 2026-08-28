package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;
import java.util.Map;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentController API 契约测试。
 * <p>
 * 验证 GET /api/agents 接口的正向调用与异常处理。Controller 仅做委派：调用
 * {@link AdminApplicationService#listAgents(boolean, WorkspaceId)} 与
 * {@link AdminApplicationService#listTools()}， 再通过 {@code AgentResponse.from(...)} 转换为响应
 * DTO。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：includeHidden=false + 有效 workspaceId 返回 200 + 不含 hidden 的 AgentResponse</li>
 * <li>正向：includeHidden=true 返回 200 + 含 hidden Agent</li>
 * <li>正向：workspaceId 为 null（不传参）时返回 200 + 内置+全局级 Agent</li>
 * <li>反向：service 抛 IllegalArgumentException（workspaceId 不存在）→ 400 BAD_REQUEST</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR（兜底分支）</li>
 * </ul>
 */
@WebFluxTest(controllers = AgentController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { AgentController.class, GlobalExceptionHandler.class })
class AgentControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** 内置 PRIMARY Agent（hidden=false，scope=EMBEDDED），用于正向用例 */
	private static AgentDefinition builtinPrimaryAgent() {
		return new AgentDefinition("coder", "coder", "编码 Agent", "你是一个编码 Agent", 50, AgentMode.PRIMARY);
	}

	/**
	 * hidden SUBAGENT（hidden=true，scope=EMBEDDED），用于 includeHidden=true 用例。
	 * <p>
	 * ponytail: 使用全参构造器是唯一能设置 hidden=true 的入口（简化构造器固定 hidden=false）。
	 * </p>
	 */
	private static AgentDefinition hiddenSubagent() {
		return new AgentDefinition("hidden-1", "hidden-1", null, null, "隐藏 Agent", "系统提示词", List.of(), 50,
				AgentMode.SUBAGENT, true, null, null, null, null, null, null, Map.of(), ResourceScope.EMBEDDED,
				ConfigSource.YUEMO);
	}

	/** 全局级 PRIMARY Agent（hidden=false，scope=GLOBAL），用于 workspaceId 为空用例 */
	private static AgentDefinition globalPrimaryAgent() {
		return new AgentDefinition("custom-1", "custom-1", null, null, "全局自定义 Agent", "系统提示词", List.of(), 50,
				AgentMode.PRIMARY, false, null, null, null, null, null, null, Map.of(), ResourceScope.GLOBAL,
				ConfigSource.YUEMO);
	}

	/**
	 * GET
	 * /api/agents?includeHidden=false&workspaceId=550e8400-e29b-41d4-a716-446655440000
	 * 应返回 200 + 不含 hidden 的 AgentResponse
	 */
	@Test
	void should_return_200_when_include_hidden_false_with_workspace() {
		when(service.listAgents(false, WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(List.of(builtinPrimaryAgent()));
		when(service.listTools()).thenReturn(List.of("read_file", "write_file"));
		webClient.get()
			.uri("/api/agents?includeHidden=false&workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.agents")
			.isArray()
			.jsonPath("$.agents[0].name")
			.isEqualTo("coder")
			.jsonPath("$.agents[0].displayName")
			.isEqualTo("coder")
			.jsonPath("$.agents[0].hidden")
			.isEqualTo(false)
			.jsonPath("$.agents[0].scope")
			.isEqualTo("embedded")
			.jsonPath("$.agents[0].tools[0]")
			.isEqualTo("read_file")
			.jsonPath("$.agents[0].tools[1]")
			.isEqualTo("write_file");
		verify(service).listAgents(false, WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
		verify(service).listTools();
	}

	/**
	 * GET /api/agents?includeHidden=true&workspaceId=550e8400-e29b-41d4-a716-446655440000
	 * 应返回 200 + 含 hidden Agent
	 */
	@Test
	void should_return_200_when_include_hidden_true() {
		when(service.listAgents(true, WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenReturn(List.of(builtinPrimaryAgent(), hiddenSubagent()));
		when(service.listTools()).thenReturn(List.of());
		webClient.get()
			.uri("/api/agents?includeHidden=true&workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.agents")
			.isArray()
			.jsonPath("$.agents.length()")
			.isEqualTo(2)
			.jsonPath("$.agents[1].name")
			.isEqualTo("hidden-1")
			.jsonPath("$.agents[1].hidden")
			.isEqualTo(true);
		verify(service).listAgents(true, WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"));
	}

	/**
	 * GET /api/agents（不带 workspaceId）应返回 200 + 内置+全局级 Agent。
	 * <p>
	 * 验证 Controller 在 workspaceId 缺省时传 null 给 service（service 内部按"仅内置+全局级"语义处理）。
	 * </p>
	 */
	@Test
	void should_return_200_when_workspace_id_is_null() {
		when(service.listAgents(false, (WorkspaceId) null))
			.thenReturn(List.of(builtinPrimaryAgent(), globalPrimaryAgent()));
		when(service.listTools()).thenReturn(List.of());
		webClient.get()
			.uri("/api/agents")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.agents")
			.isArray()
			.jsonPath("$.agents.length()")
			.isEqualTo(2)
			.jsonPath("$.agents[0].scope")
			.isEqualTo("embedded")
			.jsonPath("$.agents[1].scope")
			.isEqualTo("global");
		verify(service).listAgents(false, (WorkspaceId) null);
	}

	/** service 抛 IllegalArgumentException（workspaceId 不存在）应返回 400 + code=BAD_REQUEST */
	@Test
	void should_return_400_when_workspace_not_found() {
		when(service.listAgents(false, WorkspaceId.of("660e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new IllegalArgumentException("未找到 workspaceId 对应的已注册工作区: 660e8400-e29b-41d4-a716-446655440000"));
		webClient.get()
			.uri("/api/agents?workspaceId=660e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isBadRequest()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_bad_request")
			.jsonPath("$.message")
			.isEqualTo("请求参数错误: 未找到 workspaceId 对应的已注册工作区: 660e8400-e29b-41d4-a716-446655440000");
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_unknown_exception() {
		when(service.listAgents(false, WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new RuntimeException("注册表读取异常"));
		webClient.get()
			.uri("/api/agents?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
