package com.yuemo.ai.chat.infrastructure.ai.tool.executor.websearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.WebSearchProviderChoice;
import com.yuemo.ai.chat.domain.enums.WebSearchProviderType;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.websearch.WebSearchDecision;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.WebSearchOutput;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.SearchResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.WebSearchProvider;
import com.yuemo.ai.chat.infrastructure.ai.tool.web.WebSearchProviderHealth;

/**
 * {@link WebSearchToolExecutor} 降级链路单元测试。
 * <p>
 * 覆盖 spec 的 <b>Requirement: Web 搜索降级链路</b>（用户选定 provider → Mega 兜底）：
 * </p>
 * <ul>
 * <li>用户选定 provider 成功：直接返回结果，不降级 Mega。</li>
 * <li>用户选定 provider 抛异常：捕获并降级 Mega，Mega 成功则返回 Mega 结果。</li>
 * <li>用户选定 provider 探针不可用：跳过该 provider，降级 Mega。</li>
 * <li>用户选定 provider + Mega 都失败：返回 EXECUTION_FAILED 失败结果。</li>
 * <li>用户选定 provider 返回空列表：视为成功，不降级 Mega，返回「未找到」文本。</li>
 * </ul>
 *
 * <p>
 * <b>测试策略</b>：mock 所有 {@link WebSearchProvider} Bean + {@link WebSearchProviderHealth}
 * 探针缓存 + {@link ToolConfigPort} 配置端口，验证 {@code WebSearchToolExecutor.execute} 调用流：
 * </p>
 * <ul>
 * <li>用户选定 provider 是否被调用（verify search 调用次数）。</li>
 * <li>Mega 是否被调用（验证降级触发）。</li>
 * <li>返回结果中的 providerType 字段（验证实际命中层）。</li>
 * <li>失败时 resultCode 是否为 EXECUTION_FAILED。</li>
 * </ul>
 *
 * <p>
 * <b>strictness=LENIENT</b>：默认 stub 所有 provider 的 search 与 name， 但单个测试只用到其中一两个； lenient
 * 模式避免 UnnecessaryStubbingException。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebSearchToolExecutorTest {

	@Mock
	private WebSearchProvider searxngProvider;

	@Mock
	private WebSearchProvider bochaProvider;

	@Mock
	private WebSearchProvider megaProvider;

	@Mock
	private WebSearchProviderHealth health;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	@Mock
	private ToolCallRequest<?> toolCallRequest;

	private WebSearchToolExecutor executor;

	/** 测试用搜索结果样本 */
	private static final List<SearchResult> SAMPLE_RESULTS = List
		.of(new SearchResult("标题1", "https://example.com/1", "摘要1", null, 1));

	@BeforeEach
	void setUp() {
		// 桩所有 provider 的 name() 标识
		when(searxngProvider.name()).thenReturn(WebSearchProviderType.SEARXNG);
		when(bochaProvider.name()).thenReturn(WebSearchProviderType.BOCHA);
		when(megaProvider.name()).thenReturn(WebSearchProviderType.MEGA);

		executor = new WebSearchToolExecutor(List.of(searxngProvider, bochaProvider, megaProvider), health);
	}

	/**
	 * 构造执行上下文，指定用户选定 provider。
	 * @param choice 用户选定 provider
	 * @return 执行上下文（携带 mock ToolConfigPort 与 ToolCallRequest）
	 */
	private ToolExecutionContext ctxWithProvider(WebSearchProviderChoice choice) {
		ToolConfigPort.Web web = org.mockito.Mockito.mock(ToolConfigPort.Web.class);
		ToolConfigPort.Web.Search search = org.mockito.Mockito.mock(ToolConfigPort.Web.Search.class);
		lenient().when(toolConfigPort.web()).thenReturn(web);
		lenient().when(web.search()).thenReturn(search);
		lenient().when(search.provider()).thenReturn(choice);
		lenient().when(search.defaultCount()).thenReturn(8);
		return new ToolExecutionContext(toolCallRequest, toolConfigPort, streamCallbacks);
	}

	/**
	 * 场景：provider=searxng + searxng 抛异常 → 降级 Mega，Mega 成功。
	 * <p>
	 * 验证降级链路对 searxng 同样生效（证明降级逻辑不绑定特定 provider）。
	 * </p>
	 */
	@Test
	void execute_searxng抛异常_降级Mega成功() throws Exception {
		when(health.isAvailable(WebSearchProviderType.SEARXNG)).thenReturn(true);
		when(searxngProvider.search(anyString(), anyInt())).thenThrow(new RuntimeException("searxng 不可达"));
		when(megaProvider.search(anyString(), anyInt())).thenReturn(SAMPLE_RESULTS);

		ToolExecutionResult result = executor.execute(new WebSearchDecision.SearchWeb("query", 5, null),
				ctxWithProvider(WebSearchProviderChoice.SEARXNG));

		assertThat(result.isSuccess()).isTrue();
		assertThat(((WebSearchOutput) result.structured()).provider()).isEqualTo(WebSearchProviderType.MEGA);
		verify(searxngProvider, times(1)).search(eq("query"), eq(5));
		verify(megaProvider, times(1)).search(eq("query"), eq(5));
	}

	/**
	 * 场景：provider=searxng + searxng 失败 + Mega 也失败 → 返回 EXECUTION_FAILED。
	 * <p>
	 * 验证降级链路全失败时：resultCode=EXECUTION_FAILED；structured=null（失败不携带 payload）； content
	 * 含错误文本。
	 * </p>
	 */
	@Test
	void execute_searxng和Mega都失败_返回EXECUTION_FAILED() throws Exception {
		when(health.isAvailable(WebSearchProviderType.SEARXNG)).thenReturn(true);
		when(searxngProvider.search(anyString(), anyInt())).thenThrow(new RuntimeException("searxng 失败"));
		when(megaProvider.search(anyString(), anyInt())).thenThrow(new RuntimeException("mega 也失败"));

		ToolExecutionResult result = executor.execute(new WebSearchDecision.SearchWeb("query", 5, null),
				ctxWithProvider(WebSearchProviderChoice.SEARXNG));

		assertThat(result.isSuccess()).isFalse();
		assertThat(result.resultCode()).isEqualTo(ToolResultCode.EXECUTION_FAILED);
		assertThat(result.structured()).isNull();
		assertThat(result.text()).contains("降级链路全部失败");
		verify(searxngProvider, times(1)).search(eq("query"), eq(5));
		verify(megaProvider, times(1)).search(eq("query"), eq(5));
	}

	/**
	 * 场景：用户选定 provider 返回空列表 → 视为成功，不降级 Mega，返回「未找到」文本。
	 * <p>
	 * 验证空结果是搜索完成的语义（与 spec 一致：0 条结果视为成功不降级）； structured=null（successText 工厂）； content
	 * 含「未找到」文本。
	 * </p>
	 */
	@Test
	void execute_provider返回空列表_视为成功不降级() throws Exception {
		when(health.isAvailable(WebSearchProviderType.SEARXNG)).thenReturn(true);
		when(searxngProvider.search(anyString(), anyInt())).thenReturn(List.of());

		ToolExecutionResult result = executor.execute(new WebSearchDecision.SearchWeb("test-query", 5, null),
				ctxWithProvider(WebSearchProviderChoice.SEARXNG));

		assertThat(result.isSuccess()).isTrue();
		assertThat(result.structured()).isNull();
		assertThat(result.text()).contains("未找到", "test-query");
		verify(searxngProvider, times(1)).search(eq("test-query"), eq(5));
		verify(megaProvider, never()).search(anyString(), anyInt());
	}

	/**
	 * 场景：count=0 时用配置 defaultCount 兜底（验证 count 兜底逻辑）。
	 * <p>
	 * 决策阶段 count=null 透传为 0，executor 应用 searchCfg.defaultCount() 覆盖。 验证 search 收到的 count
	 * 是 defaultCount（=8）而非 0。
	 * </p>
	 */
	@Test
	void execute_count为0_用defaultCount兜底() throws Exception {
		when(health.isAvailable(WebSearchProviderType.SEARXNG)).thenReturn(true);
		when(searxngProvider.search(anyString(), eq(8))).thenReturn(SAMPLE_RESULTS);

		ToolExecutionResult result = executor.execute(new WebSearchDecision.SearchWeb("query", 0, null),
				ctxWithProvider(WebSearchProviderChoice.SEARXNG));

		assertThat(result.isSuccess()).isTrue();
		verify(searxngProvider, times(1)).search(eq("query"), eq(8));
	}

	/**
	 * 场景：provider=bocha + 探针可用 + bocha 返回结果 → 成功，不降级 Mega。
	 * <p>
	 * 补齐第三个可选 provider 的覆盖，证明 toProviderType 映射对 BOCHA 同样正确。
	 * </p>
	 */
	@Test
	void execute_bocha成功_不降级Mega() throws Exception {
		when(health.isAvailable(WebSearchProviderType.BOCHA)).thenReturn(true);
		when(bochaProvider.search(anyString(), anyInt())).thenReturn(SAMPLE_RESULTS);

		ToolExecutionResult result = executor.execute(new WebSearchDecision.SearchWeb("query", 5, null),
				ctxWithProvider(WebSearchProviderChoice.BOCHA));

		assertThat(result.isSuccess()).isTrue();
		assertThat(((WebSearchOutput) result.structured()).provider()).isEqualTo(WebSearchProviderType.BOCHA);
		verify(bochaProvider, times(1)).search(eq("query"), eq(5));
		verify(megaProvider, never()).search(anyString(), anyInt());
	}

}
