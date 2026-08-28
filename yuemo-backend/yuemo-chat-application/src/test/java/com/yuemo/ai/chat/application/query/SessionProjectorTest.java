package com.yuemo.ai.chat.application.query;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.StepStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.AssistantMessage;
import com.yuemo.ai.chat.domain.model.session.message.AssistantTool;
import com.yuemo.ai.chat.domain.model.session.message.SessionMessage;
import com.yuemo.ai.chat.domain.model.session.message.ToolStateError;
import com.yuemo.ai.chat.domain.model.session.usage.FinishReason;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SessionProjector#finalizeOrphanTurns} 兜底终结单元测试。
 * <p>
 * 覆盖场景：busy 跳过、空内容跳过、正常兜底 finalize 为错误态、幂等性、已终结 turn 不受影响。 不启动 Spring 容器，纯领域模型测试。
 * </p>
 */
@DisplayName("SessionProjector finalizeOrphanTurns 兜底终结")
class SessionProjectorTest {

	private static final Instant T1 = Instant.parse("2026-07-26T03:36:01Z");

	private static final SessionId SID = SessionId.of("ses_test");

	private static final ModelSelector MODEL = ModelSelector.of("openai-compatible", "test-model");

	/** 构造带 seq 的 EventEnvelope */
	private static EventEnvelope envelope(SessionEvent event, long seq) {
		return new EventEnvelope(EventId.of("evt_" + seq), "test", event, seq, null);
	}

	/**
	 * 构造未终结的 turn 事件序列（TurnStarted + StepStarted + ToolStarted，builder 有内容但未 finalize）
	 */
	private static List<EventEnvelope> unfinishedTurnWithContent() {
		return List.of(
				envelope(
						new TurnStarted(SessionId.of("ses_test"), TurnId.of("turn_1"), PromptMessageId.of("msg_user_1"),
								AssistantMessageId.of("amsg_asst_1"), "coder", MODEL, T1, null),
						1),
				envelope(new StepStarted(SessionId.of("ses_test"), TurnId.of("turn_1"), StepId.of("step_1"), "coder",
						MODEL, T1), 2),
				envelope(new ToolStarted(SessionId.of("ses_test"), TurnId.of("turn_1"), StepId.of("step_1"),
						ToolCallId.of("call_1"), "WebSearch", Map.of("query", "test"), null, T1), 3));
	}

	@Nested
	@DisplayName("busy 状态")
	class BusyTest {

		@Test
		@DisplayName("sessionBusy=true 时跳过，messages 不变")
		void shouldSkipWhenBusy() {
			SessionProjector projector = new SessionProjector();
			projector.projectIncremental(unfinishedTurnWithContent());

			projector.finalizeOrphanTurns(SID, true);

			assertThat(projector.messages()).isEmpty();
		}

	}

	@Nested
	@DisplayName("正常兜底")
	class FinalizeTest {

		@Test
		@DisplayName("未终结 turn 兜底为错误态 AssistantMessage")
		void shouldFinalizeAsError() {
			SessionProjector projector = new SessionProjector();
			projector.projectIncremental(unfinishedTurnWithContent());

			projector.finalizeOrphanTurns(SID, false);

			List<SessionMessage> msgs = projector.messages();
			assertThat(msgs).hasSize(1);
			assertThat(msgs.get(0)).isInstanceOf(AssistantMessage.class);
			AssistantMessage am = (AssistantMessage) msgs.get(0);
			assertThat(am.finish()).isEqualTo(FinishReason.ERROR);
			assertThat(am.error()).isNotNull();
			assertThat(am.error().code()).isEqualTo(AppError.TURN_TRUNCATED_BY_INCOMPLETE.code());
			assertThat(am.content()).isNotEmpty();
			// 验证 running 工具被降级为 error 态
			assertThat(am.content().get(0)).isInstanceOf(AssistantTool.class);
			assertThat(((AssistantTool) am.content().get(0)).state()).isInstanceOf(ToolStateError.class);
		}

	}

	@Nested
	@DisplayName("空内容跳过")
	class EmptyContentTest {

		@Test
		@DisplayName("turn builder 无内容时不持久化空 AssistantMessage")
		void shouldSkipEmptyBuilder() {
			SessionProjector projector = new SessionProjector();
			// 只有 TurnStarted，没有 StepStarted/ToolStarted，builder 无内容
			projector.projectIncremental(List.of(envelope(new TurnStarted(SessionId.of("ses_test"), TurnId.of("turn_1"),
					PromptMessageId.of("msg_user_1"), AssistantMessageId.of("amsg_asst_1"), "coder", MODEL, T1, null),
					1)));

			projector.finalizeOrphanTurns(SID, false);

			assertThat(projector.messages()).isEmpty();
		}

	}

	@Nested
	@DisplayName("幂等性")
	class IdempotentTest {

		@Test
		@DisplayName("多次调用不会重复 finalize")
		void shouldNotDuplicateOnRepeatedCall() {
			SessionProjector projector = new SessionProjector();
			projector.projectIncremental(unfinishedTurnWithContent());

			projector.finalizeOrphanTurns(SID, false);
			projector.finalizeOrphanTurns(SID, false);

			assertThat(projector.messages()).hasSize(1);
		}

	}

	@Nested
	@DisplayName("已终结 turn 不受影响")
	class FinalizedTurnTest {

		@Test
		@DisplayName("已收到 TurnEnded 的 turn 保持成功态，不被兜底覆盖")
		void shouldNotAffectFinalizedTurn() {
			SessionProjector projector = new SessionProjector();
			// 在未终结事件序列后追加 TurnEnded
			var events = new java.util.ArrayList<>(unfinishedTurnWithContent());
			events.add(envelope(new TurnEnded(SessionId.of("ses_test"), TurnId.of("turn_1"), T1, null), 4));
			projector.projectIncremental(events);

			projector.finalizeOrphanTurns(SID, false);

			List<SessionMessage> msgs = projector.messages();
			assertThat(msgs).hasSize(1);
			AssistantMessage am = (AssistantMessage) msgs.get(0);
			// 已终结 turn 保持成功态（STOP），不是错误态（ERROR）
			assertThat(am.finish()).isNotEqualTo(FinishReason.ERROR);
			assertThat(am.error()).isNull();
		}

	}

}
