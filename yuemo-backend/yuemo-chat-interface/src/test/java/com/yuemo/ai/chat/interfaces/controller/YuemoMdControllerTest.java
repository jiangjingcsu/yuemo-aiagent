package com.yuemo.ai.chat.interfaces.controller;

import java.nio.file.Path;
import java.util.List;

import com.yuemo.ai.chat.application.service.AdminApplicationService;
import com.yuemo.ai.chat.domain.enums.ConfigSource;
import com.yuemo.ai.chat.domain.enums.ResourceScope;
import com.yuemo.ai.chat.domain.model.configuration.YuemoMdDefinition;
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
 * YuemoMdController API 契约测试。
 * <p>
 * 验证 GET /api/yuemo-md?workspaceId=&lt;id&gt; 的正向调用与异常处理。
 * </p>
 * <p>
 * 测试覆盖：
 * </p>
 * <ul>
 * <li>正向：workspaceId 有效值 → 200 + 双层（global + project）YuemoMd</li>
 * <li>正向：workspaceId 缺省（null）→ 200 + 仅全局层 YuemoMd</li>
 * <li>反向：service 抛 IllegalArgumentException（workspaceId 不存在）→ 400 BAD_REQUEST</li>
 * <li>反向：service 抛 RuntimeException → 500 INTERNAL_ERROR（兜底分支）</li>
 * </ul>
 */
@WebFluxTest(controllers = YuemoMdController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { YuemoMdController.class, GlobalExceptionHandler.class })
class YuemoMdControllerTest {

	@Autowired
	WebTestClient webClient;

	@MockitoBean
	AdminApplicationService service;

	/** GET /api/yuemo-md?workspaceId=ws-1 应返回 200 + 双层（global + project）YuemoMd */
	@Test
	void should_return_200_with_two_layers_when_workspace_id_exists() {
		List<YuemoMdDefinition> definitions = List.of(
				new YuemoMdDefinition(ResourceScope.GLOBAL, "# 全局 Yuemo", ConfigSource.YUEMO, Path.of("Yuemo.md")),
				new YuemoMdDefinition(ResourceScope.PROJECT, "# 项目 Yuemo", ConfigSource.YUEMO,
						Path.of("project", "Yuemo.md")));
		when(service.listYuemoMd(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000"))).thenReturn(definitions);
		webClient.get()
			.uri("/api/yuemo-md?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.yuemoMd[0].scope")
			.isEqualTo("global")
			.jsonPath("$.yuemoMd[0].content")
			.isEqualTo("# 全局 Yuemo")
			.jsonPath("$.yuemoMd[1].scope")
			.isEqualTo("project")
			.jsonPath("$.yuemoMd[1].content")
			.isEqualTo("# 项目 Yuemo");
	}

	/** GET /api/yuemo-md（不带 workspaceId）应返回 200 + 仅全局层 YuemoMd */
	@Test
	void should_return_200_with_global_only_when_workspace_id_absent() {
		List<YuemoMdDefinition> definitions = List
			.of(new YuemoMdDefinition(ResourceScope.GLOBAL, "# 仅全局 Yuemo", ConfigSource.YUEMO, Path.of("Yuemo.md")));
		when(service.listYuemoMd(isNull())).thenReturn(definitions);
		webClient.get()
			.uri("/api/yuemo-md")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.yuemoMd.length()")
			.isEqualTo(1)
			.jsonPath("$.yuemoMd[0].scope")
			.isEqualTo("global")
			.jsonPath("$.yuemoMd[0].content")
			.isEqualTo("# 仅全局 Yuemo");
	}

	/** service 抛 IllegalArgumentException（workspaceId 不存在）应返回 400 + code=BAD_REQUEST */
	@Test
	void should_return_400_when_workspace_id_not_found() {
		when(service.listYuemoMd(WorkspaceId.of("00000000-0000-0000-0000-000000000000")))
			.thenThrow(new IllegalArgumentException("未找到 workspaceId 对应的已注册工作区: 00000000-0000-0000-0000-000000000000"));
		webClient.get()
			.uri("/api/yuemo-md?workspaceId=00000000-0000-0000-0000-000000000000")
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
		when(service.listYuemoMd(WorkspaceId.of("550e8400-e29b-41d4-a716-446655440000")))
			.thenThrow(new RuntimeException("磁盘 IO 异常"));
		webClient.get()
			.uri("/api/yuemo-md?workspaceId=550e8400-e29b-41d4-a716-446655440000")
			.exchange()
			.expectStatus()
			.is5xxServerError()
			.expectBody()
			.jsonPath("$.code")
			.isEqualTo("app_internal_error")
			.jsonPath("$.message")
			.isEqualTo("服务器内部错误");
	}

}
