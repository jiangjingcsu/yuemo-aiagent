package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.AgentMode;
import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.capability.agent.AgentDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.registry.AgentRegistry;

/**
 * {@link AgentsSectionProvider} Agent 列表段渲染逻辑单元测试。
 * <p>
 * 核心验证：仅主 Agent 场景产出、子 Agent 场景防递归、条目只含名字与描述（不附工具清单）。
 * </p>
 */
class AgentsSectionProviderTest {

	private final AgentRegistry agentRegistry = mock(AgentRegistry.class);

	private final AgentsSectionProvider provider = new AgentsSectionProvider(agentRegistry);

	private SystemPromptContext ctx() {
		Workspace workspace = Workspace.create("测试工作区", Path.of("."));
		return new SystemPromptContext(workspace, null, SystemPromptContext.MAIN_SESSION_DEPTH, ToolMode.ALL, Set.of());
	}

	/** 无权限限制的子 Agent（permissions 为空，canInvokeTool 恒 true） */
	private AgentDefinition generalAgent() {
		return new AgentDefinition("general", "general", "通用子 Agent，可处理多种类型任务", "prompt", 50, AgentMode.SUBAGENT);
	}

	@Test
	void 无可选子Agent时不产出段落() {
		when(agentRegistry.listAgents(any())).thenReturn(List.of());

		assertThat(provider.provide(ctx())).isEmpty();
	}

	@Test
	void 条目仅列出名字与描述() {
		when(agentRegistry.listAgents(any())).thenReturn(List.of(generalAgent()));

		assertThat(provider.provide(ctx())).singleElement().satisfies(sec -> {
			String text = sec.text();
			assertThat(text).contains("# 可用 Agent");
			assertThat(text).contains("- general: 通用子 Agent，可处理多种类型任务");
			// 仅名字与描述，不附带工具清单
			assertThat(text).doesNotContain("(Tools:");
			// 段尾附防重复指引
			assertThat(text).contains("无需自身再重复执行该任务。");
			// 段尾附多 Agent 并发委派指引
			assertThat(text).contains("请在单条消息中发送多个工具调用，以便它们并发运行。");
			// 段尾附"先消化发现再决定下一步"指引
			assertThat(text).endsWith("子 Agent 结果回传后，先消化其发现再决定下一步（续做同一子 Agent / 新开 / 亲自处理），不要原样转发。");
		});
	}

	@Test
	void 子Agent场景跳过本段防递归() {
		when(agentRegistry.listAgents(any())).thenReturn(List.of(generalAgent()));
		Workspace workspace = Workspace.create("测试工作区", Path.of("."));
		SystemPromptContext subagentCtx = new SystemPromptContext(workspace, null,
				SystemPromptContext.MAIN_SESSION_DEPTH + 1, ToolMode.ALL, Set.of());

		assertThat(provider.provide(subagentCtx)).isEmpty();
	}

	@Test
	void 段落标识为AGENTS() {
		when(agentRegistry.listAgents(any())).thenReturn(List.of(generalAgent()));

		assertThat(provider.provide(ctx())).singleElement()
			.satisfies(sec -> assertThat(sec.key()).isEqualTo(UserSectionKey.AGENTS));
	}

}