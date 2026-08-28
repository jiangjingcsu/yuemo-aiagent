package com.yuemo.ai.chat.infrastructure.event;

import java.util.List;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.session.event.AskTimedOut;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * YuemoPermissionAskCoordinator 单入口 publish 测试。
 *
 * <p>
 * 验证 ask 方法通过 {@link EventPublisher#publish} 单入口发布 PermissionAsked 事件（设计文档 4.4 节）：
 * <ul>
 * <li>main agent 场景（{@code childSessionId=null}）：publish 推送到当前 session</li>
 * <li>subagent 场景（{@code childSessionId!=null}）：publish 推送到父 session（参数 sessionId）</li>
 * </ul>
 * </p>
 *
 * <p>
 * 由于 ask 内部 {@link java.util.concurrent.CompletableFuture#get} 阻塞等待用户回复，测试用
 * {@code doThrow} 在 publish 调用时立即抛 {@link RuntimeException} 中断 ask，避免阻塞 60s 默认超时。
 * {@link RuntimeException} 在 publish 调用后抛出， Mockito 仍能 verify 该次调用。
 * </p>
 *
 * <p>
 * <b>strictness=LENIENT</b>：未使用的 stubbing 不报错--main agent 场景与 subagent 场景 stub 不同的
 * sessionId， lenient 模式避免 UnnecessaryStubbingException。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class YuemoPermissionAskCoordinatorTest {

	@Mock
	private EventPublisher eventPublisher;

	@Mock
	private BusinessConfigPort businessConfigPort;

	@Mock
	private Workspace workspace;

	private YuemoPermissionAskCoordinator coordinator;

	@BeforeEach
	void setUp() {
		coordinator = new YuemoPermissionAskCoordinator(eventPublisher, businessConfigPort);
	}

	/**
	 * main agent 场景：{@code childSessionId=null}，publish 推送到当前 session。
	 * <p>
	 * 验证：eventPublisher.publish 被调用，sessionId=当前 session。
	 * </p>
	 */
	@Test
	void ask_mainAgent_走publish推当前session() {
		// given: publish 调用时立即抛异常中断 ask（避免阻塞等待用户回复 60s）
		SessionId sessionId = SessionId.of("ses_1");
		doThrow(new RuntimeException("test interrupt")).when(eventPublisher).publish(any(), eq(sessionId));

		// when + then: ask 在 publish 抛异常后立即终止，方法整体抛 RuntimeException
		assertThrows(RuntimeException.class, () -> coordinator.ask(sessionId, null, workspace, TurnId.of("turn_1"),
				StepId.of("step_1"), ToolCallId.of("call1"), "Bash", "{}"));

		// then: 验证 publish 被调用，sessionId=当前 session
		verify(eventPublisher).publish(any(), eq(sessionId));
	}

	/**
	 * subagent 场景：{@code childSessionId!=null}，publish 推送到父 session。
	 * <p>
	 * 验证：eventPublisher.publish 被调用，sessionId=父 session（parentSid）。
	 * </p>
	 */
	@Test
	void ask_subagent_走publish推父session() {
		// given: publish 调用时立即抛异常中断 ask（避免阻塞等待用户回复 60s）
		SessionId parentSid = SessionId.of("ses_parent");
		SessionId childSid = SessionId.of("ses_child");
		doThrow(new RuntimeException("test interrupt")).when(eventPublisher).publish(any(), eq(parentSid));

		// when + then: ask 在 publish 抛异常后立即终止，方法整体抛 RuntimeException
		assertThrows(RuntimeException.class, () -> coordinator.ask(parentSid, childSid, workspace, TurnId.of("turn_1"),
				StepId.of("step_1"), ToolCallId.of("call1"), "Bash", "{}"));

		// then: 验证 publish 被调用，sessionId=父 session（parentSid）
		verify(eventPublisher).publish(any(), eq(parentSid));
	}

	/**
	 * 询问超时：先发布 PermissionAsked，随后发布 AskTimedOut 通知前端关闭弹框，并继续抛超时异常。
	 * <p>
	 * 验证：超时后 publish 共两次（PermissionAsked + AskTimedOut），AskTimedOut 按 askId 关前端弹框， 方法整体抛
	 * {@link TimeoutException}（工具走失败路径，与前端弹框关闭解耦）。
	 * </p>
	 */
	@Test
	void ask_超时_发布AskTimedOut并继续抛异常() {
		// given: 超时秒数为 0，awaitReply 立即抛 TimeoutException
		SessionId sessionId = SessionId.of("ses_timeout");
		BusinessConfigSnapshot snapshot = mock(BusinessConfigSnapshot.class);
		ChatSettings.ChatSection chat = mock(ChatSettings.ChatSection.class);
		ChatSettings.Ask askConfig = mock(ChatSettings.Ask.class);
		when(businessConfigPort.current()).thenReturn(snapshot);
		when(snapshot.chat()).thenReturn(chat);
		when(chat.ask()).thenReturn(askConfig);
		when(askConfig.timeoutSeconds()).thenReturn(0L);

		// when + then: ask 超时抛 TimeoutException
		assertThrows(TimeoutException.class, () -> coordinator.ask(sessionId, null, workspace, TurnId.of("turn_1"),
				StepId.of("step_1"), ToolCallId.of("call1"), "Bash", "{}"));

		// then: 先发布 PermissionAsked，随后发布 AskTimedOut（共两次 publish）
		ArgumentCaptor<SessionEvent> captor = ArgumentCaptor.forClass(SessionEvent.class);
		verify(eventPublisher, times(2)).publish(captor.capture(), eq(sessionId));
		List<SessionEvent> events = captor.getAllValues();
		assertEquals(1, events.stream().filter(e -> e instanceof PermissionAsked).count());
		assertEquals(1, events.stream().filter(e -> e instanceof AskTimedOut).count());
	}

}
