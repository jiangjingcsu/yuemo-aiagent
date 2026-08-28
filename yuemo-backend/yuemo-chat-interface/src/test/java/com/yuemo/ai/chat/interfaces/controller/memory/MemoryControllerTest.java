package com.yuemo.ai.chat.interfaces.controller.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.yuemo.ai.chat.application.service.MemoryDistillCoordinator;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.interfaces.advice.GlobalExceptionHandler;
import com.yuemo.ai.chat.interfaces.dto.MemoryTypeMetaResponse;

/**
 * MemoryController API 契约测试 —— 覆盖类型元数据端点 GET /api/memories/meta。
 * <p>
 * /meta 仅返回全部记忆类型的短名/描述/重要性/会话类型标记，作为类型文案的唯一权威来源， 前端据此构建展示映射，无需前后端各维护一份标签。
 * </p>
 */
@WebFluxTest(controllers = MemoryController.class)
@Import(GlobalExceptionHandler.class)
@ContextConfiguration(classes = { MemoryController.class, GlobalExceptionHandler.class })
class MemoryControllerTest {

	@Autowired
	WebTestClient webClient;

	// meta 端点不消费这两个依赖，但作为构造参数需显式 mock
	@MockitoBean
	MemoryOperations memoryOperations;

	@MockitoBean
	MemoryDistillCoordinator distillCoordinator;

	/** GET /api/memories/meta 应返回全部 9 种类型的元数据 */
	@Test
	void should_return_all_9_types_when_query_meta() {
		var list = webClient.get()
			.uri("/api/memories/meta")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(MemoryTypeMetaResponse.class)
			.returnResult()
			.getResponseBody();

		assertThat(list).hasSize(9);
		assertThat(list).extracting(MemoryTypeMetaResponse::name)
			.containsExactlyElementsOf(Arrays.stream(MemoryType.values()).map(MemoryType::name).toList());
	}

	/** meta 项应包含中文短名、描述、默认重要性与会话历史标记 */
	@Test
	void should_carry_label_desc_importance_and_session_flag() {
		var list = webClient.get()
			.uri("/api/memories/meta")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBodyList(MemoryTypeMetaResponse.class)
			.returnResult()
			.getResponseBody();

		// 每项 label/desc 非空，且会话历史类（SESSION_SUMMARY/SESSION_INSIGHT）标记为 true
		assertThat(list).allSatisfy(m -> {
			assertThat(m.label()).isNotBlank();
			assertThat(m.desc()).isNotBlank();
		});
		assertThat(list).filteredOn(m -> m.name().equals("SESSION_SUMMARY") || m.name().equals("SESSION_INSIGHT"))
			.allMatch(MemoryTypeMetaResponse::sessionType);
	}

	/** POST /api/memories/repair-compaction-summaries 应转发修复并返回修复条数 */
	@Test
	void should_repair_compaction_summaries() {
		when(memoryOperations.repairCompactionSummaries()).thenReturn(3);

		var count = webClient.post()
			.uri("/api/memories/repair-compaction-summaries")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody(Integer.class)
			.returnResult()
			.getResponseBody();

		assertThat(count).isEqualTo(3);
	}

}