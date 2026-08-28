package com.yuemo.ai.chat.application.service;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.port.gateway.ToolReachabilityPort.ToolReachability;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link YuemoChatContextAssemblerImpl#filterUnavailableTools} 单元测试。
 * <p>
 * 固化「探测驱动的工具过滤」行为：按当前 turn 的工具可达性快照，从全量允许集剔除运行时不可用工具——bash 不可用 （Windows WSL stub 未装）时剔除
 * Bash；记忆未启用或 embedding 不可达时剔除记忆工具（RecallMemory）。 使这些工具不进 LLM 可见的 tools
 * 数组（固定集/定义集/白名单/deferred 全部随全量允许集派生）， 根治 LLM 先调不可用工具失败数次的问题； 皆可用或集合本身不含时 保持原样（不复制）。
 * </p>
 */
@DisplayName("YuemoChatContextAssemblerImpl.filterUnavailableTools 工具过滤")
class YuemoChatContextAssemblerImplTest {

	private static final String BASH = ToolType.BASH.toolName();

	private static final String READ = ToolType.FILE_READ.toolName();

	private static final String POWER_SHELL = ToolType.POWER_SHELL.toolName();

	private static final String RECALL_MEMORY = ToolType.RECALL_MEMORY.toolName();

	/** 构造指定可达性的快照 */
	private static ToolReachability reach(boolean bash, boolean memory) {
		return new ToolReachability(bash, memory, bash ? "可用" : "不可用（请使用 PowerShell）");
	}

	@Test
	@DisplayName("bash 与记忆均可达：工具集原样返回（同一实例，不复制）")
	void shouldKeepSetUnchangedWhenAllReachable() {
		Set<String> allAllowed = Set.of(READ, BASH, POWER_SHELL, RECALL_MEMORY);
		Set<String> result = YuemoChatContextAssemblerImpl.filterUnavailableTools(allAllowed, reach(true, true));
		assertThat(result).isSameAs(allAllowed).containsExactlyInAnyOrder(READ, BASH, POWER_SHELL, RECALL_MEMORY);
	}

	@Test
	@DisplayName("bash 不可用：剔除 Bash，其余工具保留（PowerShell/记忆仍在供 LLM 选择）")
	void shouldRemoveBashWhenUnavailable() {
		Set<String> allAllowed = Set.of(READ, BASH, POWER_SHELL, RECALL_MEMORY);
		Set<String> result = YuemoChatContextAssemblerImpl.filterUnavailableTools(allAllowed, reach(false, true));
		assertThat(result).containsExactlyInAnyOrder(READ, POWER_SHELL, RECALL_MEMORY).doesNotContain(BASH);
	}

	@Test
	@DisplayName("bash 不可用但集合不含 Bash：原样返回（不引入无谓复制）")
	void shouldKeepSetUnchangedWhenNoBashInSet() {
		Set<String> allAllowed = Set.of(READ, POWER_SHELL, RECALL_MEMORY);
		Set<String> result = YuemoChatContextAssemblerImpl.filterUnavailableTools(allAllowed, reach(false, true));
		assertThat(result).isSameAs(allAllowed).containsExactlyInAnyOrder(READ, POWER_SHELL, RECALL_MEMORY);
	}

	@Test
	@DisplayName("记忆不可用：剔除记忆工具（RecallMemory），其余工具保留（bash 可见）")
	void shouldRemoveMemoryToolWhenMemoryUnavailable() {
		Set<String> allAllowed = Set.of(READ, BASH, RECALL_MEMORY);
		Set<String> result = YuemoChatContextAssemblerImpl.filterUnavailableTools(allAllowed, reach(true, false));
		assertThat(result).containsExactlyInAnyOrder(READ, BASH).doesNotContain(RECALL_MEMORY);
	}

	@Test
	@DisplayName("bash 与记忆均不可用：两者一并剔除")
	void shouldRemoveBashAndMemoryToolWhenBothUnavailable() {
		Set<String> allAllowed = Set.of(READ, BASH, POWER_SHELL, RECALL_MEMORY);
		Set<String> result = YuemoChatContextAssemblerImpl.filterUnavailableTools(allAllowed, reach(false, false));
		assertThat(result).containsExactlyInAnyOrder(READ, POWER_SHELL).doesNotContain(BASH, RECALL_MEMORY);
	}

}
