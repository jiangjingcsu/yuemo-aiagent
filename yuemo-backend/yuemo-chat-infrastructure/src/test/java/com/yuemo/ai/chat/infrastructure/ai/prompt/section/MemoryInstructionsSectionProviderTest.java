package com.yuemo.ai.chat.infrastructure.ai.prompt.section;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ToolMode;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.chatcontext.SystemPromptContext;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort.ToolReachability;

/**
 * {@link MemoryInstructionsSectionProvider} 记忆使用说明段单元测试。
 * <p>
 * 核心验证：记忆不可用时不产出本段（与记忆工具被过滤同源）；可用时产出稳定指令段， 含工具清单与 self-search 检索引导，且归属
 * {@link UserSectionKey#MEMORY}。
 * </p>
 */
class MemoryInstructionsSectionProviderTest {

	private final ToolReachabilityPort reachabilityPort = mock(ToolReachabilityPort.class);

	private final MemoryInstructionsSectionProvider provider = new MemoryInstructionsSectionProvider(reachabilityPort);

	private SystemPromptContext ctx() {
		Workspace workspace = Workspace.create("测试工作区", Path.of("."));
		return new SystemPromptContext(workspace, null, SystemPromptContext.MAIN_SESSION_DEPTH, ToolMode.ALL, Set.of());
	}

	@Test
	void 记忆不可用时不产出本段() {
		when(reachabilityPort.current()).thenReturn(ToolReachability.unknown());

		assertThat(provider.provide(ctx())).isEmpty();
	}

	@Test
	void 记忆可用时产出稳定指令段且归属MEMORY() {
		when(reachabilityPort.current()).thenReturn(new ToolReachability(true, true, "可用"));

		assertThat(provider.provide(ctx())).singleElement().satisfies(sec -> {
			assertThat(sec.key()).isEqualTo(UserSectionKey.MEMORY);
			String text = sec.text();
			assertThat(text).startsWith("# 记忆系统\n\n");
			// 工具清单（对齐 LLM 可见工具名：仅 RecallMemory，写入/删除已收敛为系统自动管理）
			assertThat(text).contains("RecallMemory");
			assertThat(text).doesNotContain("SaveMemory", "ListMemories", "DeleteMemory");
			// 系统自动维护说明（替代原手动保存指引）
			assertThat(text).contains("记忆由系统自动维护");
			// self-search 引导：索引未覆盖的往事可主动检索
			assertThat(text).contains("索引未覆盖的往事，可主动调用 RecallMemory 检索");
			// 内容注入语义说明（<memory-context> 围栏）
			assertThat(text).contains("<memory-context>");
		});
	}

	@Test
	void 段落标识为MEMORY() {
		when(reachabilityPort.current()).thenReturn(new ToolReachability(true, true, "可用"));

		assertThat(provider.sectionKey()).isEqualTo(UserSectionKey.MEMORY);
	}

}
