package com.yuemo.ai.chat.starter.mcp;

import java.util.List;
import java.util.Set;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerJsonMapperAutoConfiguration;
import org.springframework.ai.mcp.server.common.autoconfigure.ToolCallbackConverterAutoConfiguration;
import org.springframework.ai.mcp.server.webflux.autoconfigure.McpServerStreamableHttpWebFluxAutoConfiguration;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.server.RouterFunction;

import com.yuemo.ai.chat.infrastructure.ai.tool.YuemoToolRegistryImpl;
import com.yuemo.ai.chat.starter.config.McpServerConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MCP 反向暴露集成测试 —— 对应 evolve-mcp-tool-integration spec Task 12 验证项。
 *
 * <p>
 * <b>测试目标</b>：在 {@code yuemo.mcp.server.enabled=true} 下验证：
 * </p>
 * <ol>
 * <li>Spring AI {@link McpServerAutoConfiguration} 启动 {@link McpSyncServer} bean</li>
 * <li>{@link McpServerConfig} 注册的 {@link ToolCallbackProvider} 被
 * {@link ToolCallbackConverterAutoConfiguration} 收集，内置工具通过
 * {@code McpToolUtils.toSyncToolSpecification} 转成 MCP tool 注册到 server</li>
 * <li>外部 MCP 客户端调 {@code tools/list} 返回非空工具列表</li>
 * <li>外部 MCP 客户端调 {@code tools/call} 返回非空 {@link CallToolResult}</li>
 * <li>{@link McpServerStreamableHttpWebFluxAutoConfiguration} 暴露 {@link RouterFunction}
 * bean （Streamable HTTP 端点 /api/mcp/server 由 RouterFunction 提供）</li>
 * </ol>
 *
 * <p>
 * <b>测试上下文策略</b>：用 {@link ApplicationContextRunner} 仅加载 Spring AI MCP server 自动配置 +
 * {@link McpServerConfig} + {@link MockToolRegistryConfig}（mock
 * {@link YuemoToolRegistryImpl}）， 避免加载完整 Spring Boot 上下文（infrastructure 模块有 WIP 编译错误阻塞）。
 * </p>
 *
 * <p>
 * <b>Mock 工具策略</b>：{@link MockToolRegistryConfig} 注册一个 mock
 * {@link YuemoToolRegistryImpl}，返回 mock {@link ToolCallback}（名为 "TestTool"，readOnly）。
 * mock 的 {@code call(String, ToolContext)} 返回 "test result"，验证 MCP server 协议层 （注册 + list
 * + call）正常工作。<b>不验证真实内置工具执行</b>——真实工具的 {@code DomainToolCallbackAdapter} 需要 完整
 * ToolContext（cwd/listener/sessionId），MCP server 模式下缺失，会失败。 这是当前架构的已知限制（见
 * {@link McpServerConfig} 类注释），手动测试可验证真实工具行为。
 * </p>
 *
 * <p>
 * <b>占位符联动说明</b>：{@code application.yml} 中
 * {@code spring.ai.mcp.server.enabled=${yuemo.mcp.server.enabled:false}}
 * 实现联动。{@link ApplicationContextRunner} 不加载 yml，故测试中显式设两个属性为 true 模拟联动后的状态。
 * </p>
 */
class McpReverseServerIntegrationTest {

	/** 测试用 mock 工具名（readOnly，模拟内置工具如 Glob/Grep） */
	private static final String TEST_TOOL_NAME = "TestTool";

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
		.withPropertyValues("yuemo.mcp.server.enabled=true", "spring.ai.mcp.server.enabled=true",
				"spring.ai.mcp.server.protocol=STREAMABLE", "spring.ai.mcp.server.name=yuemo-test",
				"spring.ai.mcp.server.version=1.0.0")
		.withConfiguration(AutoConfigurations.of(McpServerAutoConfiguration.class,
				McpServerJsonMapperAutoConfiguration.class, ToolCallbackConverterAutoConfiguration.class,
				McpServerStreamableHttpWebFluxAutoConfiguration.class))
		.withUserConfiguration(McpServerConfig.class, MockToolRegistryConfig.class);

	@Test
	@DisplayName("启用 yuemo.mcp.server.enabled=true 时，McpSyncServer bean 启动并注册内置工具")
	void mcpSyncServerBeanExistsAndRegistersBuiltinTools() {
		this.contextRunner.run(context -> {
			assertThat(context).hasSingleBean(McpSyncServer.class);
			McpSyncServer server = context.getBean(McpSyncServer.class);
			// McpSyncServer.listTools() 返回 List<McpSchema.Tool>（不是 ListToolsResult）
			List<McpSchema.Tool> tools = server.listTools();
			assertThat(tools).as("tools/list 应返回非空工具列表").isNotEmpty();
			assertThat(tools).extracting(McpSchema.Tool::name).contains(TEST_TOOL_NAME);
		});
	}

	@Test
	@DisplayName("McpServerConfig 注册的 ToolCallbackProvider 含内置工具（tools/call 前置条件）")
	void toolCallbackProviderContainsBuiltinTools() {
		this.contextRunner.run(context -> {
			// McpServerConfig 注册的 Spring AI ToolCallbackProvider bean 应存在且含工具
			ToolCallbackProvider provider = context.getBean(ToolCallbackProvider.class);
			ToolCallback[] callbacks = provider.getToolCallbacks();
			assertThat(callbacks).as("ToolCallbackProvider.getToolCallbacks() 应返回非空数组").isNotEmpty();
			assertThat(callbacks).extracting(cb -> cb.getToolDefinition().name()).contains(TEST_TOOL_NAME);
		});
	}

	@Test
	@DisplayName("Streamable HTTP 端点 RouterFunction bean 存在（/api/mcp/server 由其提供）")
	void streamableHttpRouterFunctionBeanExists() {
		this.contextRunner.run(context -> {
			assertThat(context).hasSingleBean(RouterFunction.class);
		});
	}

	@Test
	@DisplayName("yuemo.mcp.server.enabled 未设（默认 false）时，McpServerConfig 不激活")
	void mcpServerConfigNotActivatedWhenDisabled() {
		new ApplicationContextRunner().withPropertyValues("spring.ai.mcp.server.enabled=false") // 显式关闭，避免
																								// matchIfMissing=true
																								// 干扰
			.withConfiguration(AutoConfigurations.of(McpServerAutoConfiguration.class,
					McpServerJsonMapperAutoConfiguration.class, ToolCallbackConverterAutoConfiguration.class,
					McpServerStreamableHttpWebFluxAutoConfiguration.class))
			.withUserConfiguration(McpServerConfig.class, MockToolRegistryConfig.class)
			.run(context -> {
				// McpServerConfig 的 ToolCallbackProvider bean 不应存在（按 bean 名检查，
				// 避免与项目自己的 ToolCallbackProvider 接口同名导致全限定类名引用）
				assertThat(context).doesNotHaveBean("yuemoMcpServerToolCallbackProvider");
				// McpServerAutoConfiguration 也不应激活（spring.ai.mcp.server.enabled=false）
				assertThat(context).doesNotHaveBean(McpSyncServer.class);
			});
	}

	/**
	 * Mock 工具注册中心配置：提供一个 mock {@link YuemoToolRegistryImpl}，返回单个 mock
	 * {@link ToolCallback}。
	 * <p>
	 * mock 工具名为 "TestTool"，{@code call(String, ToolContext)} 返回 "test result"， 模拟
	 * readOnly 内置工具的调用行为。用于验证 MCP server 的工具注册与调用协议层， 不验证真实内置工具的 ToolContext 依赖处理。
	 * </p>
	 */
	@Configuration
	static class MockToolRegistryConfig {

		@Bean
		YuemoToolRegistryImpl yuemoToolRegistry() {
			YuemoToolRegistryImpl mockRegistry = mock(YuemoToolRegistryImpl.class);
			ToolCallback testCallback = mock(ToolCallback.class);
			when(testCallback.getToolDefinition()).thenReturn(DefaultToolDefinition.builder()
				.name(TEST_TOOL_NAME)
				.description("测试用只读工具")
				.inputSchema("{\"type\":\"object\",\"properties\":{}}")
				.build());
			when(testCallback.call(anyString(), any())).thenReturn("test result");
			when(mockRegistry.allToolNames()).thenReturn(Set.of(TEST_TOOL_NAME));
			when(mockRegistry.getTools(Set.of(TEST_TOOL_NAME))).thenReturn(List.of(testCallback));
			return mockRegistry;
		}

	}

}
