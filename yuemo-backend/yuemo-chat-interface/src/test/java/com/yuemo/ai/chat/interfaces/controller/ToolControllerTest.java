package com.yuemo.ai.chat.interfaces.controller;

import java.util.List;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDescription;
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
 * ToolController API 契约测试。
 * <p>
 * 验证 {@code GET /api/tools/details} 接口的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：返回 200 + ToolDetailResponse（含工具列表，scope 序列化为 code 字符串）</li>
 * <li>正向：返回 200 + 空列表（无工具注册时）</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR（兜底分支）</li>
 * </ul>
 * <p>
 * ponytail: ToolController 无参数，故不需要测 workspaceId 边界用例；接口仅 1 个，反向只测 1 条路径避免冗余。
 * </p>
 */
@WebFluxTest(controllers = ToolController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { ToolController.class, GlobalExceptionHandler.class })
class ToolControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** GET /api/tools/details 应返回 200 + 工具列表，scope 字段序列化为 code（如 "embedded"） */
	@Test
	void should_return_200_with_tool_details() {
		List<ToolDescription> tools = List.of(new ToolDescription("Read", "读取文件内容", ResourceScope.EMBEDDED),
				new ToolDescription("Write", "写入文件内容", ResourceScope.EMBEDDED));
		when(service.listToolDescriptions()).thenReturn(tools);
		webClient.get()
			.uri("/api/tools/details")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.tools")
			.isArray()
			.jsonPath("$.tools[0].name")
			.isEqualTo("Read")
			.jsonPath("$.tools[0].description")
			.isEqualTo("读取文件内容")
			.jsonPath("$.tools[0].scope")
			.isEqualTo("embedded")
			.jsonPath("$.tools[1].name")
			.isEqualTo("Write")
			.jsonPath("$.tools[1].scope")
			.isEqualTo("embedded");
	}

	/** GET /api/tools/details 应返回 200 + 空列表（无工具注册时） */
	@Test
	void should_return_200_with_empty_list_when_no_tools() {
		when(service.listToolDescriptions()).thenReturn(List.of());
		webClient.get()
			.uri("/api/tools/details")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.tools")
			.isArray()
			.jsonPath("$.tools")
			.isEmpty();
	}

	/** service 抛 RuntimeException 应返回 500 + code=INTERNAL_ERROR（兜底分支） */
	@Test
	void should_return_500_when_service_throws_exception() {
		when(service.listToolDescriptions()).thenThrow(new RuntimeException("注册表初始化失败"));
		webClient.get()
			.uri("/api/tools/details")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error");
	}

}
