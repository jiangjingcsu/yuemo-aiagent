package com.yuemo.ai.chat.application.stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.application.content.ContentReloadCoordinator;
import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.service.TurnScopedCache;
import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.session.Session;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.port.executor.AgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.TtsRequester;
import com.yuemo.ai.chat.domain.port.gateway.TtsTriggerPolicy;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.StepEndContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolFailContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolStartContext;
import com.yuemo.ai.chat.domain.port.gateway.streamcallbacks.ToolSuccessContext;
import com.yuemo.ai.chat.domain.port.permission.PermissionAskPort;
import com.yuemo.ai.chat.domain.port.question.UserQuestionAskPort;
import com.yuemo.ai.chat.domain.port.registry.ModelRegistry;
import com.yuemo.ai.chat.domain.port.registry.ToolRegistry;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.TodoRepository;
import com.yuemo.ai.chat.domain.port.snapshot.FileSnapshotPort;
import com.yuemo.ai.chat.domain.service.PermissionService;

import tools.jackson.databind.ObjectMapper;

/**
 * 用户取消后迟到回调防护测试（缺口 G3）。
 * <p>
 * 取消时 wireCompletion 同步终结 turn（activeTurn=null），工具线程收尾后的迟到回调
 * （onToolSuccess/onToolFail/onStepEnd）不得再向已终结聚合根发命令抛 IllegalStateException。
 * 场景：session.currentStepId() 返回 null（turn 已终结）。
 * </p>
 */
class OrchestratorStreamCallbacksLateCallbackTest {

	private Session session;

	private EventBus eventBus;

	private OrchestratorStreamCallbacks callbacks;

	@BeforeEach
	void setUp() {
		session = mock(Session.class);
		eventBus = mock(EventBus.class);
		when(session.id()).thenReturn(SessionId.of("ses_test"));
		when(session.currentStepId()).thenReturn(null); // turn 已终结（用户取消后）
		callbacks = new OrchestratorStreamCallbacks(session, mock(ChatContext.class), eventBus,
				mock(TtsTriggerPolicy.class), mock(TtsRequester.class), mock(TtsTextProcessor.class),
				mock(PermissionAskPort.class), mock(AgentExecutor.class), mock(UserQuestionAskPort.class),
				mock(SessionRepository.class), mock(TodoRepository.class), mock(FileSnapshotPort.class),
				mock(ObjectMapper.class), mock(TurnScopedCache.class), mock(PermissionService.class),
				mock(ModelRegistry.class), mock(ToolRegistry.class), mock(ContentReloadCoordinator.class));
	}

	@Test
	void 迟到onStepEnd跳过且不抛异常() {
		// StepEndContext 构造校验：finish 非空、files 非空列表（见其 compact constructor）
		assertThatCode(() -> callbacks.onStepEnd(new StepEndContext(FinishReason.STOP, null, null, List.of())))
			.doesNotThrowAnyException();
		verify(eventBus, never()).publish(any(), any());
	}

	@Test
	void 迟到onToolSuccess跳过且不抛异常() {
		// ToolSuccessContext 构造校验：result 非空（见其 compact constructor）
		assertThatCode(() -> callbacks.onToolSuccess(new ToolSuccessContext(ToolCallId.of("call_1"), "bash",
				new ToolResult(null, List.of(), List.of()), null)))
			.doesNotThrowAnyException();
		verify(eventBus, never()).publish(any(), any());
	}

	@Test
	void 迟到onToolFail跳过且不抛异常() {
		ErrorInfo error = new ErrorInfo("用户取消", ToolResultCode.EXECUTION_FAILED.code(), null,
				ToolResultCode.EXECUTION_FAILED.retryable());
		assertThatCode(() -> callbacks.onToolFail(new ToolFailContext(ToolCallId.of("call_1"), "bash", error, null)))
			.doesNotThrowAnyException();
		verify(eventBus, never()).publish(any(), any());
	}

	@Test
	void 迟到onToolStart跳过且不抛异常() {
		assertThatCode(
				() -> callbacks.onToolStart(new ToolStartContext(ToolCallId.of("call_1"), "bash", Map.of(), null)))
			.doesNotThrowAnyException();
		verify(eventBus, never()).publish(any(), any());
	}

}