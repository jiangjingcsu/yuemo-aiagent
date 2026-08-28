package com.yuemo.ai.chat.starter.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.yuemo.ai.chat.application.workflow.WorkflowAgentAdapter;
import com.yuemo.ai.chat.application.workflow.WorkflowOrchestrator;
import com.yuemo.ai.chat.application.workflow.WorkflowProgressPublisher;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowOrchestratorPort;
import com.yuemo.ai.chat.domain.port.workflow.WorkflowScriptExecutorPort;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.workflow.WorkflowToolExecutor;

import tools.jackson.databind.json.JsonMapper;

/**
 * Workflow 装配循环打破验证（ApplicationContextRunner 精准装配循环涉及的 bean）。
 * <p>
 * 复现装配环：toolRegistry → List&lt;ToolExecutor&gt;（含 workflowToolExecutor）→
 * workflowOrchestrator → workflowAgentAdapter → ToolRegistry。{@code WorkflowAgentAdapter}
 * 用 {@code withBean(Class)} 让 Spring 通过<b>构造器注入</b>创建，从而验证其构造器上的
 * {@code @Lazy ToolRegistry} 是否真正打破循环： 若注解缺失，Spring 立即解析 ToolRegistry 触发循环依赖异常（本测试失败）。
 * </p>
 */
@DisplayName("Workflow 装配循环打破")
class WorkflowAssemblingTest {

	@Test
	void 装配无循环依赖() {
		ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(WfConfig.class)
			// 关键：让 Spring 自动构造（构造器注入识别 @Lazy ToolRegistry），而非 @Bean 手动 new
			.withBean(WorkflowAgentAdapter.class);

		runner.run(ctx -> {
			assertThat(ctx).hasNotFailed();
			assertThat(ctx).hasSingleBean(WorkflowAgentAdapter.class);
			assertThat(ctx).hasSingleBean(WorkflowOrchestrator.class);
			assertThat(ctx).hasSingleBean(WorkflowProgressPublisher.class);
			assertThat(ctx).hasSingleBean(WorkflowToolExecutor.class);
			assertThat(ctx).hasSingleBean(ToolRegistry.class);
		});
	}

	@Configuration(proxyBeanMethods = false)
	static class WfConfig {

		@Bean
		WorkflowProgressPublisher workflowProgressPublisher(EventPublisher eventPublisher) {
			return new WorkflowProgressPublisher(eventPublisher);
		}

		@Bean
		WorkflowOrchestrator workflowOrchestrator(WorkflowScriptExecutorPort scriptExecutor,
				WorkflowAgentAdapter agentAdapter, WorkflowProgressPublisher publisher) {
			return new WorkflowOrchestrator(scriptExecutor, agentAdapter, publisher);
		}

		@Bean
		WorkflowToolExecutor workflowToolExecutor(WorkflowOrchestratorPort orchestrator) {
			return new WorkflowToolExecutor(orchestrator);
		}

		/**
		 * 关键 bean：注入全部 ToolExecutor（含 workflowToolExecutor），制造与生产一致的循环起点。 mock
		 * 即可：本测试只验证装配，不验证白名单逻辑（allToolNames 不在解析期调用）。
		 */
		@Bean
		ToolRegistry toolRegistry(java.util.List<ToolExecutor<?>> executors) {
			return mock(ToolRegistry.class);
		}

		@Bean
		WorkflowScriptExecutorPort workflowScriptExecutorPort() {
			return mock(WorkflowScriptExecutorPort.class);
		}

		@Bean
		EventPublisher eventPublisher() {
			return mock(EventPublisher.class);
		}

		@Bean
		AgentRegistry agentRegistry() {
			return mock(AgentRegistry.class);
		}

		@Bean
		tools.jackson.databind.ObjectMapper objectMapper() {
			return JsonMapper.builder().build();
		}

	}

}