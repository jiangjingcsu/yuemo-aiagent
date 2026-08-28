package com.yuemo.ai.chat.application.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.capability.tool.workflow.AgentRunResult;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowProgressEvent;
import com.yuemo.ai.chat.domain.model.capability.tool.workflow.WorkflowRunStatus;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowAgentProgress;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowEnded;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowPhaseChanged;
import com.yuemo.ai.chat.domain.model.session.event.WorkflowStarted;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;

/**
 * {@link WorkflowProgressPublisher} 事件桥接测试：引擎事件 → SessionEvent 经 EventPublisher 推送。
 * <p>
 * 覆盖：注册 runId→sessionId 后各引擎事件发布对应 SessionEvent；未注册的 run 只维护快照不推 SSE。
 * </p>
 */
@DisplayName("工作流进度事件桥接")
class WorkflowProgressPublisherTest {

	private EventPublisher eventPublisher;

	private WorkflowProgressPublisher publisher;

	private static final SessionId SID = SessionId.of("ses_test");

	@BeforeEach
	void setUp() {
		eventPublisher = mock(EventPublisher.class);
		publisher = new WorkflowProgressPublisher(eventPublisher);
		publisher.register("run-1", SID);
	}

	@Test
	void 引擎事件转换为对应SessionEvent() {
		AtomicReference<SessionEvent> last = new AtomicReference<>();
		org.mockito.Mockito.doAnswer(inv -> {
			last.set(inv.getArgument(0));
			return null;
		}).when(eventPublisher).publish(any(), any());

		publisher.emit(new WorkflowProgressEvent.RunStarted("run-1", "wf1", null));
		assertThat(last.get()).isInstanceOf(WorkflowStarted.class);
		assertThat(((WorkflowStarted) last.get()).runId()).isEqualTo("run-1");
		assertThat(((WorkflowStarted) last.get()).workflowName()).isEqualTo("wf1");

		publisher.emit(new WorkflowProgressEvent.PhaseStarted("run-1", "Research"));
		assertThat(last.get()).isInstanceOf(WorkflowPhaseChanged.class);
		assertThat(((WorkflowPhaseChanged) last.get()).phase()).isEqualTo("Research");
		assertThat(((WorkflowPhaseChanged) last.get()).done()).isFalse();

		publisher.emit(new WorkflowProgressEvent.AgentStarted("run-1", 1, "a1", "Research"));
		WorkflowAgentProgress ap = (WorkflowAgentProgress) last.get();
		assertThat(ap.agentId()).isEqualTo(1);
		assertThat(ap.status()).isEqualTo("running");

		publisher
			.emit(new WorkflowProgressEvent.AgentDone("run-1", 1, "a1", "Research", new AgentRunResult.Ok("out", 5)));
		assertThat(((WorkflowAgentProgress) last.get()).resultKind()).isEqualTo("ok");

		publisher.emit(new WorkflowProgressEvent.RunDone("run-1", WorkflowRunStatus.COMPLETED, "result", null));
		assertThat(last.get()).isInstanceOf(WorkflowEnded.class);
		assertThat(((WorkflowEnded) last.get()).status()).isEqualTo("completed");
		assertThat(((WorkflowEnded) last.get()).returnValue()).isEqualTo("result");
	}

	@Test
	void 未注册run只维护快照不推SSE() {
		publisher.emit(new WorkflowProgressEvent.RunStarted("run-orphan", "wf", null));

		verify(eventPublisher, never()).publish(any(), any());
		// 快照仍维护（供编排层查询）
		assertThat(publisher.get("run-orphan")).isNotNull();
	}

}