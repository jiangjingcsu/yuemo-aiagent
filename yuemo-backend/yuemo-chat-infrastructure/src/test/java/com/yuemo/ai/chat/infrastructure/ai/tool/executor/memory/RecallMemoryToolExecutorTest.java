package com.yuemo.ai.chat.infrastructure.ai.tool.executor.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.memory.RecallMemoryDecision;
import com.yuemo.ai.chat.domain.model.capability.tool.memory.RecallMemoryInput;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryId;
import com.yuemo.ai.chat.domain.model.memory.MemoryMetadata;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.config.ToolConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.StreamCallbacks;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;

/**
 * {@link RecallMemoryToolExecutor} 主动召回执行器单元测试。
 * <p>
 * 覆盖语义记忆召回（scope=memory）输出携带记忆 ID，以及 scope=session 检索当前会话历史原文（L2 情景记忆）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RecallMemory 工具执行器")
class RecallMemoryToolExecutorTest {

	@Mock
	private MemoryOperations memoryOps;

	@Mock
	private ToolConfigPort toolConfigPort;

	@Mock
	private StreamCallbacks streamCallbacks;

	private RecallMemoryToolExecutor executor;

	@BeforeEach
	void setUp() {
		executor = new RecallMemoryToolExecutor(memoryOps);
	}

	@Test
	void 语义召回结果包含记忆ID() {
		Memory memory = Memory.rebuild(MemoryId.of("mem_60495d27a9214126"), "用户的名字是\"韩立\"", MemoryType.USER_PROFILE,
				MemoryScope.GLOBAL, MemoryMetadata.create(null, null, null, null, null), Instant.now(), Instant.now(),
				Instant.now(), 0, MemoryStatus.ACTIVE, 0.9f, null);
		Workspace workspace = Workspace.create("项目A", Path.of("d:/proj-a"));
		when(memoryOps.recallForAgent("用户的名字", workspace.id(), 5))
			.thenReturn(new MemoryRecallResult(List.of(memory), null));

		ToolExecutionResult result = executor.execute(new RecallMemoryDecision("用户的名字", 5, "memory"), ctxOf(workspace));

		assertThat(result.isSuccess()).isTrue();
		assertThat(result.text()).contains("[ID: mem_60495d27a9214126]");
		assertThat(result.text()).contains("[USER_PROFILE] 用户的名字是\"韩立\"");
	}

	@Test
	void 无相关记忆返回未找到提示() {
		when(memoryOps.recallForAgent("不存在的内容", null, 5)).thenReturn(new MemoryRecallResult(List.of(), null));

		ToolExecutionResult result = executor.execute(new RecallMemoryDecision("不存在的内容", 5, "memory"), ctxOf(null));

		assertThat(result.isSuccess()).isTrue();
		assertThat(result.text()).isEqualTo("未找到相关记忆");
	}

	@Test
	void 语义召回限定当前工作区防跨项目泄漏() {
		Workspace workspace = Workspace.create("项目A", Path.of("d:/proj-a"));
		when(memoryOps.recallForAgent("查询", workspace.id(), 5)).thenReturn(new MemoryRecallResult(List.of(), null));

		executor.execute(new RecallMemoryDecision("查询", 5, "memory"), ctxOf(workspace));

		// 召回携带当前工作区上下文：范围限定为 GLOBAL + 当前工作区记忆，不检索其他项目
		verify(memoryOps).recallForAgent("查询", workspace.id(), 5);
	}

	@Test
	void session作用域检索当前会话历史原文() {
		when(streamCallbacks.currentSessionId()).thenReturn(SessionId.of("ses_test_1"));
		when(memoryOps.searchSessionHistory("关键词", SessionId.of("ses_test_1"), 5))
			.thenReturn(List.of(new MemoryOperations.SessionHit(SessionId.of("ses_test_1"), "用户", "我的名字叫韩立")));

		ToolCallRequest<RecallMemoryInput> request = new ToolCallRequest<>(new RecallMemoryInput("关键词", 5, "session"),
				"", "call_test_1", null, null, 0);
		ToolExecutionContext ctx = new ToolExecutionContext(request, toolConfigPort, streamCallbacks);

		ToolExecutionResult result = executor.execute(new RecallMemoryDecision("关键词", 5, "session"), ctx);

		assertThat(result.isSuccess()).isTrue();
		assertThat(result.text()).contains("当前会话历史");
		assertThat(result.text()).contains("我的名字叫韩立");
	}

	/** 构造携带指定工作区的执行上下文（workspace 可为 null，模拟无工作区上下文的后备场景） */
	private ToolExecutionContext ctxOf(Workspace workspace) {
		ToolCallRequest<RecallMemoryInput> request = new ToolCallRequest<>(new RecallMemoryInput("查询", 5, "memory"), "",
				"call_mem_1", workspace, null, 0);
		return new ToolExecutionContext(request, toolConfigPort, streamCallbacks);
	}

}
