package com.yuemo.ai.chat.application.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import com.yuemo.ai.chat.application.result.SessionResult;
import com.yuemo.ai.chat.application.result.WorkspaceResult;
import com.yuemo.ai.chat.application.service.PermissionApplicationService;
import com.yuemo.ai.chat.application.service.SessionApplicationService;
import com.yuemo.ai.chat.application.service.WorkspaceApplicationService;
import com.yuemo.ai.chat.domain.enums.PermissionEffect;
import com.yuemo.ai.chat.domain.model.channel.lark.ChatWorkspaceBindings;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkBindOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkCardAction;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSessionOption;
import com.yuemo.ai.chat.domain.model.channel.lark.LarkSwitchCardData;
import com.yuemo.ai.chat.domain.model.configuration.LarkConfig;
import com.yuemo.ai.chat.domain.model.session.ParentInfo;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.PermissionAsked;
import com.yuemo.ai.chat.domain.model.session.event.PromptAdmitted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextDelta;
import com.yuemo.ai.chat.domain.model.session.event.ToolFailed;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnFailed;
import com.yuemo.ai.chat.domain.model.session.event.TurnStarted;
import com.yuemo.ai.chat.domain.model.session.identity.AskId;
import com.yuemo.ai.chat.domain.model.session.identity.AssistantMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.shared.ErrorInfo;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.channel.LarkBindingStore;
import com.yuemo.ai.chat.domain.port.channel.LarkConfigStore;
import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

/**
 * {@link LarkChannelService} 应用层用例测试：绑定引导卡片 + 卡片回调绑定 + 「/yuemo」切换工作区/会话。
 * <p>
 * 覆盖四条交互路径：
 * </p>
 * <ol>
 * <li><b>未绑定引导</b>：会话未绑定项目时收到消息，应发送可点选的引导卡片（列出现有 workspace）， 无可选 workspace
 * 时退化为纯文本提示。</li>
 * <li><b>卡片回调绑定</b>：用户点选按钮后回调携带 workspaceId，应完成「会话 -> 项目目录」绑定并确认； 选中的 workspace
 * 已不存在时提示且不绑定。</li>
 * <li><b>{@code /yuemo} 切换指令</b>：已绑定会话发送 {@code /yuemo} 推送「一卡两区块」切换卡片（上区工作区按钮 + 下区
 * 会话按钮）；未绑定会话退化为绑定引导。</li>
 * <li><b>切换卡片回调</b>：点选工作区切换 active 指针并重发切换卡片；点选会话切换当前用户会话绑定。</li>
 * </ol>
 * <p>
 * transport / bindingStore / configStore 用内存 Fake，application service 用 Mockito
 * mock（构造依赖过深）， 不启动 Spring 容器。回调经 {@link FakeTransport#receive} /
 * {@link FakeTransport#click} 触发，走 {@code start()} 注册的真实回调链路。
 * </p>
 */
@DisplayName("LarkChannelService 飞书通道编排")
class LarkChannelServiceTest {

	private static final String CHAT_ID = "oc_chat_1";

	private static final String USER_ID = "ou_user_1";

	private static final String W1 = "11111111-1111-1111-1111-111111111111";

	private static final String W2 = "22222222-2222-2222-2222-222222222222";

	private static final String DIR_A = "D:\\projA";

	private static final String DIR_B = "D:\\projB";

	private static final String S1 = "ses_aaa1111111";

	private static final String S2 = "ses_bbb2222222";

	private final FakeTransport transport = new FakeTransport();

	private final FakeBindingStore bindingStore = new FakeBindingStore();

	private final FakeConfigStore configStore = new FakeConfigStore(enabledConfig());

	private final WorkspaceApplicationService workspaceService = mock(WorkspaceApplicationService.class);

	private final SessionApplicationService sessionService = mock(SessionApplicationService.class);

	private final PermissionApplicationService permissionService = mock(PermissionApplicationService.class);

	private LarkChannelService service;

	/** 启用且空白名单（开放触发）的配置。 */
	private static LarkConfig enabledConfig() {
		return new LarkConfig(true, "app", "secret", List.of(), List.of(), 100L, "");
	}

	private static WorkspaceResult workspace(String id, String name, String cwd) {
		return new WorkspaceResult(WorkspaceId.of(id), name, cwd, Instant.now(), Instant.now());
	}

	private static SessionResult session(String id, String title) {
		return new SessionResult(SessionId.of(id), title, "ready", WorkspaceId.of(W1), DIR_A, null, null, null,
				"default", false, null, Instant.now(), Instant.now());
	}

	/** 以给定 workspace 列表装配服务并 start()（注册回调 + 全局镜像订阅 stub 为不推送）。 */
	private void startWithWorkspaces(List<WorkspaceResult> workspaces) {
		when(workspaceService.listWorkspaces()).thenReturn(workspaces);
		when(sessionService.subscribeGlobal()).thenReturn(Flux.never());
		service = new LarkChannelService(transport, bindingStore, configStore, workspaceService, sessionService,
				permissionService);
		service.start();
	}

	/** 预绑定「会话 -> W1(项目A)」与「会话 -> W2(项目B)」两个项目，并保持 W1 为激活工作区。 */
	private void preBindTwoWorkspaces() {
		bindingStore.bindWorkspace(CHAT_ID, W1, DIR_A, "项目A");
		bindingStore.bindWorkspace(CHAT_ID, W2, DIR_B, "项目B");
		// bindWorkspace 语义为「新绑定即激活」，测试场景需 W1 为初始激活，故显式切回
		bindingStore.switchActiveWorkspace(CHAT_ID, W1);
	}

	@AfterEach
	void tearDown() {
		if (service != null) {
			service.stop();
		}
	}

	@Nested
	@DisplayName("未绑定项目引导")
	class BindGuide {

		@Test
		@DisplayName("会话未绑定且存在 workspace 时发送引导卡片")
		void unboundSendsGuideCard() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "你好", false));

			assertThat(transport.guideChats).containsExactly(CHAT_ID);
			assertThat(transport.guideOptions).extracting(LarkBindOption::workspaceId).containsExactly(W1, W2);
			assertThat(transport.guideOptions).extracting(LarkBindOption::name).containsExactly("项目A", "项目B");
			assertThat(transport.errors).isEmpty();
			// 未绑定不触发 Agent
			verify(sessionService, never()).admitPrompt(any(), any());
		}

		@Test
		@DisplayName("会话未绑定且无任何 workspace 时退化为纯文本提示")
		void unboundNoWorkspaceFallsBackToError() {
			startWithWorkspaces(List.of());

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "你好", false));

			assertThat(transport.guideChats).isEmpty();
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("还没有可绑定的项目");
		}

	}

	@Nested
	@DisplayName("卡片回调绑定")
	class CardActionBind {

		@Test
		@DisplayName("点选有效 workspace 完成会话绑定并确认")
		void cardActionBindsWorkspace() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));

			transport.click(LarkCardAction.bindWorkspace(CHAT_ID, USER_ID, W1));

			assertThat(bindingStore.boundWorkspaces()).containsExactly(W1);
			assertThat(bindingStore.boundDirectory(W1)).contains(DIR_A);
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("已绑定当前会话到项目：项目A");
		}

		@Test
		@DisplayName("点选已不存在的 workspace 提示无效且不绑定")
		void cardActionInvalidWorkspace() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A)));

			transport.click(LarkCardAction.bindWorkspace(CHAT_ID, USER_ID, W2));

			assertThat(bindingStore.boundWorkspaces()).isEmpty();
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("所选项目已不存在");
		}

	}

	@Nested
	@DisplayName("/yuemo 切换指令")
	class SwitchCommand {

		@Test
		@DisplayName("已绑定会话发送 /yuemo 推送一卡双下拉联动切换卡片")
		void switchCommandSendsSwitchCard() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "/yuemo", false));

			assertThat(transport.switchChats).containsExactly(CHAT_ID);
			LarkSwitchCardData card = transport.switchCards.get(0);
			// 上区：全部已存在工作区下拉选项（含当前激活 W1——下拉展示当前值供识别，选中即重新绑定/切换）
			assertThat(card.activeWorkspaceId()).isEqualTo(W1);
			assertThat(card.activeWorkspaceName()).isEqualTo("项目A");
			assertThat(card.workspaces()).extracting(LarkBindOption::workspaceId).containsExactly(W1, W2);
			// 下区：当前工作区下的会话下拉选项
			assertThat(card.sessions()).extracting(LarkSessionOption::sessionId).containsExactly(S1);
			assertThat(transport.errors).isEmpty();
			verify(sessionService, never()).admitPrompt(any(), any());
		}

		@Test
		@DisplayName("仅存在一个工作区时工作区下拉仍列出该工作区（含当前激活），正常发卡")
		void switchCommandSingleWorkspaceStillListsIt() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A)));
			bindingStore.bindWorkspace(CHAT_ID, W1, DIR_A, "项目A");
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "/yuemo", false));

			LarkSwitchCardData card = transport.switchCards.get(0);
			assertThat(card.activeWorkspaceId()).isEqualTo(W1);
			assertThat(card.workspaces()).extracting(LarkBindOption::workspaceId).containsExactly(W1);
			assertThat(card.sessions()).extracting(LarkSessionOption::sessionId).containsExactly(S1);
			assertThat(transport.errors).isEmpty();
		}

		@Test
		@DisplayName("未绑定会话发送 /yuemo 退化为绑定引导")
		void switchCommandUnboundFallsBackToGuide() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A)));

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "/yuemo", false));

			assertThat(transport.switchChats).isEmpty();
			assertThat(transport.guideChats).containsExactly(CHAT_ID);
		}

	}

	@Nested
	@DisplayName("切换工作区下拉回调")
	class SwitchWorkspaceAction {

		@Test
		@DisplayName("工作区下拉选中任意已存在工作区重新绑定并原地更新卡片（不发新卡）")
		void switchWorkspaceSwitchesActiveAndUpdatesCard() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));
			when(sessionService.listSessions(WorkspaceId.of(W2), false)).thenReturn(List.of(session(S2, "对话2")));

			// 先 /yuemo 发卡（记录 cardId），再下拉选中 W2
			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "/yuemo", false));
			transport.click(LarkCardAction.selectWorkspace(CHAT_ID, USER_ID, W2));

			assertThat(bindingStore.activeWorkspaceId()).contains(W2);
			// 重新绑定 W2 并返回新切换卡数据（供回调响应更新）：active 指针更新、下区会话列表刷新为 W2 的会话
			assertThat(transport.cardActionReturns).hasSize(1);
			assertThat(transport.cardActionReturns.get(0).activeWorkspaceId()).isEqualTo(W2);
			assertThat(transport.cardActionReturns.get(0).sessions()).extracting(LarkSessionOption::sessionId)
				.containsExactly(S2);
			assertThat(transport.switchCards).hasSize(1);
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("已切换到项目：项目B");
		}

		@Test
		@DisplayName("工作区下拉选中不存在的工作区拒绝且不改绑定")
		void switchWorkspaceUnboundRejected() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();

			transport.click(LarkCardAction.selectWorkspace(CHAT_ID, USER_ID, W2 + "x"));

			assertThat(bindingStore.activeWorkspaceId()).contains(W1);
			assertThat(transport.cardActionReturns).isEmpty();
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("所选项目已不存在");
		}

		@Test
		@DisplayName("工作区下拉可选中未绑定的已存在工作区完成重新绑定")
		void selectWorkspaceCanBindUnboundWorkspace() {
			// W2 是已存在但未绑定到本会话的工作区（仅 W1 已绑定）
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			bindingStore.bindWorkspace(CHAT_ID, W1, DIR_A, "项目A");
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));
			when(sessionService.listSessions(WorkspaceId.of(W2), false)).thenReturn(List.of(session(S2, "对话2")));

			transport.receive(new LarkInboundMessage(CHAT_ID, USER_ID, "/yuemo", false));
			transport.click(LarkCardAction.selectWorkspace(CHAT_ID, USER_ID, W2));

			assertThat(bindingStore.activeWorkspaceId()).contains(W2);
			assertThat(bindingStore.boundWorkspaces()).containsExactly(W1, W2);
			assertThat(transport.cardActionReturns).hasSize(1);
			assertThat(transport.cardActionReturns.get(0).activeWorkspaceId()).isEqualTo(W2);
			assertThat(transport.cardActionReturns.get(0).sessions()).extracting(LarkSessionOption::sessionId)
				.containsExactly(S2);
		}

	}

	@Nested
	@DisplayName("切换会话卡片回调")
	class SwitchSessionAction {

		@Test
		@DisplayName("点选当前工作区下有效会话完成会话切换")
		void switchSessionUpdatesBinding() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false))
				.thenReturn(List.of(session(S1, "对话1"), session(S2, "对话2")));

			transport.click(LarkCardAction.switchSession(CHAT_ID, USER_ID, S2));

			assertThat(bindingStore.sessionBindCalls())
				.containsExactly(CHAT_ID + "->" + W1 + "->" + USER_ID + "->" + S2);
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("已切换会话");
		}

		@Test
		@DisplayName("点选不属于当前工作区的会话拒绝且不改绑定")
		void switchSessionInvalidRejected() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));

			transport.click(LarkCardAction.switchSession(CHAT_ID, USER_ID, S2));

			assertThat(bindingStore.sessionBindCalls()).isEmpty();
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("所选会话已不存在");
		}

		@Test
		@DisplayName("会话下拉选中当前工作区下有效会话完成会话切换")
		void selectSessionUpdatesBinding() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false))
				.thenReturn(List.of(session(S1, "对话1"), session(S2, "对话2")));

			transport.click(LarkCardAction.selectSession(CHAT_ID, USER_ID, S2));

			assertThat(bindingStore.sessionBindCalls())
				.containsExactly(CHAT_ID + "->" + W1 + "->" + USER_ID + "->" + S2);
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("已切换会话");
			// 返回最新切换卡数据（供回调响应更新）
			assertThat(transport.cardActionReturns).hasSize(1);
			assertThat(transport.cardActionReturns.get(0).activeSessionId()).isEqualTo(S2);
		}

		@Test
		@DisplayName("会话下拉选中不属于当前工作区的会话拒绝且不改绑定")
		void selectSessionInvalidRejected() {
			startWithWorkspaces(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			when(sessionService.listSessions(WorkspaceId.of(W1), false)).thenReturn(List.of(session(S1, "对话1")));

			transport.click(LarkCardAction.selectSession(CHAT_ID, USER_ID, S2));

			assertThat(bindingStore.sessionBindCalls()).isEmpty();
			assertThat(transport.errors).hasSize(1);
			assertThat(transport.errors.get(0)).contains("所选会话已不存在");
		}

	}

	@Nested
	@DisplayName("turn 聚合镜像")
	class TurnMirror {

		private FluxSink<EventEnvelope> globalSink;

		/** 启动服务并把全局事件流接到可编程 sink（throttle 用钳制下限 50ms：窗口内增量被节流，靠 flush 补全）。 */
		private void startTurnService(List<WorkspaceResult> workspaces) {
			when(workspaceService.listWorkspaces()).thenReturn(workspaces);
			Flux<EventEnvelope> flux = Flux.create(sink -> globalSink = sink, FluxSink.OverflowStrategy.BUFFER);
			when(sessionService.subscribeGlobal()).thenReturn(flux);
			service = new LarkChannelService(transport, bindingStore,
					new FakeConfigStore(new LarkConfig(true, "app", "secret", List.of(), List.of(), 50L, "")),
					workspaceService, sessionService, permissionService, Schedulers.immediate());
			service.start();
		}

		/** 投递一个事件信封到全局事件流（workspaceId 固定为 W1）。 */
		private void emit(SessionEvent event) {
			globalSink.next(new EventEnvelope(EventId.of("evt_x"), "type", event, 1L, WorkspaceId.of(W1)));
		}

		@Test
		@DisplayName("完整 turn 聚合到一张卡：回显用户消息、工具/询问进过程区、文本进正文、TurnEnded 收尾")
		void fullTurnAggregatesIntoSingleCard() {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			preBindTwoWorkspaces();

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_turn1");
			TurnId turnId = TurnId.of("turn_t1");
			StepId step1 = StepId.of("step_1");
			StepId step2 = StepId.of("step_2");
			ToolCallId call1 = ToolCallId.of("call_1");
			PromptMessageId userMsg = PromptMessageId.of("msg_1");

			// PromptAdmitted：仅暂存用户消息，不出站
			emit(new PromptAdmitted(sessionId, userMsg, "帮我查下今天的天气", now));
			assertThat(transport.sentTexts).isEmpty();

			// TurnStarted：建卡（空白正文占位），用户输入补发到独立元素
			emit(new TurnStarted(sessionId, turnId, userMsg, AssistantMessageId.of("amsg_1"), "main", null, now, null));
			assertThat(transport.sentTexts).containsExactly(CHAT_ID + "|");
			assertThat(transport.patchedUserInputs).containsExactly("msg-1|> 你：帮我查下今天的天气");

			// 工具开始/成功进过程区、流式文本进正文区、权限询问进过程区
			emit(new ToolStarted(sessionId, turnId, step1, call1, "Bash", Map.of(), "builtin", now));
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("⏳ Bash 运行中"));
			emit(new TextDelta(sessionId, turnId, step1, TextId.of("txt_1"), "正在查询", now));
			assertThat(transport.patchedTexts).containsExactly("msg-1|正在查询");
			emit(new ToolSuccess(sessionId, turnId, step1, call1, "Bash", new ToolResult(null, List.of(), List.of()),
					"builtin", now));
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("✅ Bash 完成"));
			emit(new PermissionAsked(sessionId, null, turnId, step2, AskId.of("ask_1"), ToolCallId.of("call_2"),
					"Write", "{}", now));
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("⚠️ 等待权限确认：Write"));

			// 后续正文在 50ms 节流窗口内被暂存，TurnEnded flush 补全；全程只建一张卡
			emit(new TextDelta(sessionId, turnId, step2, TextId.of("txt_2"), "今天晴", now));
			assertThat(transport.patchedTexts).containsExactly("msg-1|正在查询");
			emit(new TurnEnded(sessionId, turnId, now, null));
			assertThat(transport.sentTexts).hasSize(1);
			assertThat(transport.patchedTexts).containsExactly("msg-1|正在查询", "msg-1|正在查询今天晴");
		}

		@Test
		@DisplayName("TurnFailed 展示工具失败原因并收尾销毁")
		void turnFailedShowsToolFailureAndCleansUp() {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			preBindTwoWorkspaces();

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_turn2");
			TurnId turnId = TurnId.of("turn_t2");
			StepId step1 = StepId.of("step_1");
			ToolCallId call1 = ToolCallId.of("call_1");

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_1"), "跑一下", now));
			emit(new TurnStarted(sessionId, turnId, PromptMessageId.of("msg_1"), AssistantMessageId.of("amsg_1"),
					"main", null, now, null));
			emit(new ToolStarted(sessionId, turnId, step1, call1, "Bash", Map.of(), "builtin", now));
			emit(new ToolFailed(sessionId, turnId, step1, call1, "Bash",
					new ErrorInfo("命令执行超时", "tool_execution_failed", null), "builtin", now));
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("❌ Bash 失败：命令执行超时"));
			emit(new TurnFailed(sessionId, turnId, new ErrorInfo("回复失败", "app_error", null), now, null));
			assertThat(transport.sentTexts).hasSize(1);
		}

		@Test
		@DisplayName("subagent TurnStarted 委派行合并进父卡，不单独建卡")
		void subagentDelegationAppendsToParentCard() {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			preBindTwoWorkspaces();

			Instant now = Instant.now();
			SessionId parent = SessionId.of("ses_parent");
			SessionId child = SessionId.of("ses_child");
			TurnId parentTurn = TurnId.of("turn_p1");
			TurnId childTurn = TurnId.of("turn_c1");

			emit(new TurnStarted(parent, parentTurn, PromptMessageId.of("msg_1"), AssistantMessageId.of("amsg_p1"),
					"main", null, now, null));
			assertThat(transport.sentTexts).hasSize(1);

			ParentInfo parentInfo = new ParentInfo(parent, parentTurn, StepId.of("step_1"), parentTurn, "research", 1,
					"调研任务");
			emit(new TurnStarted(child, childTurn, PromptMessageId.of("msg_2"), AssistantMessageId.of("amsg_c1"),
					"research", null, now, parentInfo));

			// 委派行追加到父卡过程区，不新增卡片
			assertThat(transport.patchedProcesses).containsExactly("msg-1|🤖 委派子agent：research\n");
			assertThat(transport.sentTexts).hasSize(1);
		}

		@Test
		@DisplayName("会话项目目录未绑定任何飞书会话时 turn 事件被静默忽略，不建卡")
		void unboundDirectoryIgnoresTurn() {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			// 未绑定任何会话（无 bindings），turn 事件被静默忽略，不建卡

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_unbound");
			TurnId turnId = TurnId.of("turn_u1");

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_1"), "你好", now));
			emit(new TurnStarted(sessionId, turnId, PromptMessageId.of("msg_1"), AssistantMessageId.of("amsg_1"),
					"main", null, now, null));
			emit(new TextDelta(sessionId, turnId, StepId.of("step_1"), TextId.of("txt_1"), "hi", now));

			assertThat(transport.sentTexts).isEmpty();
			assertThat(transport.patchedTexts).isEmpty();
			assertThat(transport.patchedProcesses).isEmpty();
		}

		@Test
		@DisplayName("会话激活切到 W2 后，W1 的会话镜像不再推送到该会话（避免跨工作区串流）")
		void switchedAwayWorkspaceSkipsMirror() {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A), workspace(W2, "项目B", DIR_B)));
			preBindTwoWorkspaces();
			// 会话用 /yuemo 切到 W2，W1 仍在历史绑定里但不再是激活工作区
			bindingStore.switchActiveWorkspace(CHAT_ID, W2);

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_ws1");

			// 默认 emit 固定 workspaceId=W1，其目录 DIR_A 不再是激活指向，故不建卡
			emit(new TurnStarted(sessionId, TurnId.of("turn_ws1"), PromptMessageId.of("msg_1"),
					AssistantMessageId.of("amsg_1"), "main", null, now, null));

			assertThat(transport.sentTexts).isEmpty();
			assertThat(transport.patchedTexts).isEmpty();
			assertThat(transport.patchedProcesses).isEmpty();
		}

		@Test
		@DisplayName("TurnEnded 扫描正文追加「查看文件」按钮，点击 file_view 回调读取内容新发消息")
		void fileViewButtonAppendedAndClickSendsContent() throws Exception {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			preBindTwoWorkspaces();

			// 构造一个真实存在的临时文本文件，其绝对路径写入正文
			java.nio.file.Path tmp = java.nio.file.Files.createTempFile("yuemo-fileview-", ".txt");
			try {
				java.nio.file.Files.writeString(tmp, "hello file view");
				String absPath = tmp.toString();

				Instant now = Instant.now();
				SessionId sessionId = SessionId.of("ses_fv1");
				TurnId turnId = TurnId.of("turn_fv1");
				StepId step1 = StepId.of("step_1");

				emit(new TurnStarted(sessionId, turnId, PromptMessageId.of("msg_1"), AssistantMessageId.of("amsg_1"),
						"main", null, now, null));
				emit(new TextDelta(sessionId, turnId, step1, TextId.of("txt_1"), "生成文件：" + absPath, now));
				emit(new TurnEnded(sessionId, turnId, now, null));

				// TurnEnded 触发扫描：为存在的文件追加「查看文件」按钮（Fake 记录 fileRef/displayName）
				assertThat(transport.appendedFileViewButtons).anyMatch(s -> s.endsWith("|" + tmp.getFileName()));

				// 点击「查看」：file_view 回调 -> 读文件内容新发消息（Fake 记录 path/fileName）
				String fileRef = transport.appendedFileViewButtons.get(0).split("\\|")[1];
				transport.click(LarkCardAction.fileView(CHAT_ID, USER_ID, "card-fileview", fileRef));
				assertThat(transport.sentFileViewContents).anyMatch(s -> s.endsWith("|" + tmp.getFileName()));
			}
			finally {
				java.nio.file.Files.deleteIfExists(tmp);
			}
		}

		@Test
		@DisplayName("工具真实产出的外置文件路径也会追加「查看文件」按钮（即使正文不含该路径）")
		void toolOutputPathsAppendButtonWithoutBodyPath() throws Exception {
			startTurnService(List.of(workspace(W1, "项目A", DIR_A)));
			preBindTwoWorkspaces();

			java.nio.file.Path tmp = java.nio.file.Files.createTempFile("yuemo-toolout-", ".png");
			try {
				java.nio.file.Files.writeString(tmp, "fake png");
				String absPath = tmp.toString();

				Instant now = Instant.now();
				SessionId sessionId = SessionId.of("ses_fv2");
				TurnId turnId = TurnId.of("turn_fv2");
				StepId step1 = StepId.of("step_1");

				emit(new TurnStarted(sessionId, turnId, PromptMessageId.of("msg_1"), AssistantMessageId.of("amsg_1"),
						"main", null, now, null));
				// 工具成功且 result.outputPaths 携带真实文件路径（正文不含该路径）
				emit(new ToolSuccess(sessionId, turnId, step1, ToolCallId.of("call_out"), "Write",
						new ToolResult(null, List.of(), List.of(absPath)), "builtin", now));
				// 正文只有普通文本（不含路径），验证工具产出源仍能出按钮
				emit(new TextDelta(sessionId, turnId, step1, TextId.of("txt_1"), "已生成文件。", now));
				emit(new TurnEnded(sessionId, turnId, now, null));

				assertThat(transport.appendedFileViewButtons).anyMatch(s -> s.endsWith("|" + tmp.getFileName()));

				// 点击「查看」：.png 图片 -> 内嵌到按钮所在卡片（Fake 记录 cardId|path|displayName），不新发消息
				String fileRef = transport.appendedFileViewButtons.get(0).split("\\|")[1];
				transport.click(LarkCardAction.fileView(CHAT_ID, USER_ID, "card-toolout", fileRef));
				assertThat(transport.embeddedImages).anyMatch(s -> s.endsWith("|" + tmp.getFileName()));
				assertThat(transport.sentFileViewContents).isEmpty();
			}
			finally {
				java.nio.file.Files.deleteIfExists(tmp);
			}
		}

	}

	@Nested
	@DisplayName("权限确认按钮")
	class PermissionButton {

		private FluxSink<EventEnvelope> globalSink;

		/** 启动 turn 镜像并把事件流接到可编程 sink（throttle 钳制下限 50ms，靠 flush/flush 补全）。 */
		private void startPermissionTurn() {
			when(workspaceService.listWorkspaces()).thenReturn(List.of(workspace(W1, "项目A", DIR_A)));
			Flux<EventEnvelope> flux = Flux.create(sink -> globalSink = sink, FluxSink.OverflowStrategy.BUFFER);
			when(sessionService.subscribeGlobal()).thenReturn(flux);
			service = new LarkChannelService(transport, bindingStore,
					new FakeConfigStore(new LarkConfig(true, "app", "secret", List.of(), List.of(), 50L, "")),
					workspaceService, sessionService, permissionService, Schedulers.immediate());
			service.start();
			preBindTwoWorkspaces();
		}

		private void emit(SessionEvent event) {
			globalSink.next(new EventEnvelope(EventId.of("evt_perm"), "type", event, 1L, WorkspaceId.of(W1)));
		}

		@Test
		@DisplayName("权限询问追加按钮并保留文本行，点允许调用 resolvePermission 并更新按钮为已允许")
		void permissionButtonAppendsAndAllowResolves() {
			startPermissionTurn();

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_perm1");
			AskId askId = AskId.of("ask_perm1");
			String callId = "call_x1";

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_p"), "跑一下", now));
			emit(new TurnStarted(sessionId, TurnId.of("turn_p1"), PromptMessageId.of("msg_p"),
					AssistantMessageId.of("amsg_p1"), "main", null, now, null));
			// 权限询问：既追加按钮，又保留文本提示行
			emit(new PermissionAsked(sessionId, null, TurnId.of("turn_p1"), StepId.of("step_1"), askId,
					ToolCallId.of(callId), "Bash", "{}", now));

			// 按钮已追加（cardId|callId|tool|askId|sessionId：askId/sessionId 写入按钮
			// value，回调时原样带回）
			// 且过程区仍含文本提示
			assertThat(transport.appendedPermissionButtons).containsExactly("msg-1|call_x1|Bash|ask_perm1|ses_perm1");
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("⚠️ 等待权限确认：Bash"));

			// 点「允许」：唤醒权限询问并把按钮更新为已允许
			when(permissionService.resolvePermission(askId, PermissionEffect.ALLOW, false)).thenReturn(true);
			transport
				.click(LarkCardAction.permission(CHAT_ID, USER_ID, askId.value(), sessionId.value(), callId, "allow"));

			verify(permissionService).resolvePermission(askId, PermissionEffect.ALLOW, false);
			assertThat(transport.updatedPermissionButtons).containsExactly("msg-1|perm_call_x1|true");
		}

		@Test
		@DisplayName("点拒绝按 decision=deny 解析并更新按钮为已拒绝")
		void permissionButtonDenyResolvesAndUpdates() {
			startPermissionTurn();

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_perm2");
			AskId askId = AskId.of("ask_perm2");
			String callId = "call_x2";

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_p"), "查下", now));
			emit(new TurnStarted(sessionId, TurnId.of("turn_p2"), PromptMessageId.of("msg_p"),
					AssistantMessageId.of("amsg_p2"), "main", null, now, null));
			emit(new PermissionAsked(sessionId, null, TurnId.of("turn_p2"), StepId.of("step_1"), askId,
					ToolCallId.of(callId), "Write", "{}", now));

			when(permissionService.resolvePermission(askId, PermissionEffect.DENY, false)).thenReturn(true);
			transport
				.click(LarkCardAction.permission(CHAT_ID, USER_ID, askId.value(), sessionId.value(), callId, "deny"));

			verify(permissionService).resolvePermission(askId, PermissionEffect.DENY, false);
			assertThat(transport.updatedPermissionButtons).containsExactly("msg-1|perm_call_x2|false");
		}

		@Test
		@DisplayName("从非镜像会话点击权限按钮（不同 chatId）被归属校验拒绝，不调用 resolvePermission")
		void permissionButtonFromOtherChatRejected() {
			startPermissionTurn();

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_perm3");
			AskId askId = AskId.of("ask_perm3");
			String callId = "call_x3";

			// 该会话正在被 CHAT_ID 镜像（TurnStarted 建卡，sessionChatIds[sessionId] = [CHAT_ID]）
			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_p"), "跑一下", now));
			emit(new TurnStarted(sessionId, TurnId.of("turn_p3"), PromptMessageId.of("msg_p"),
					AssistantMessageId.of("amsg_p3"), "main", null, now, null));

			// 从另一个会话点击同一会话的权限按钮 -> 归属校验拒绝，不 resolve
			transport.click(LarkCardAction.permission("oc_chat_other", USER_ID, askId.value(), sessionId.value(),
					callId, "allow"));

			verify(permissionService, never()).resolvePermission(any(), any(), anyBoolean());
			assertThat(transport.updatedPermissionButtons).isEmpty();
		}

		@Test
		@DisplayName("点击无活跃镜像会话的权限按钮被归属校验拒绝，不调用 resolvePermission")
		void permissionButtonNoActiveMirrorRejected() {
			startPermissionTurn();

			// 该会话从未 TurnStarted，sessionChatIds 无此 session -> 归属校验拒绝
			transport.click(LarkCardAction.permission(CHAT_ID, USER_ID, "ask_perm4", "ses_perm4", "call_x4", "deny"));

			verify(permissionService, never()).resolvePermission(any(), any(), anyBoolean());
			assertThat(transport.updatedPermissionButtons).isEmpty();
		}

		@Test
		@DisplayName("组件级权限按钮新增抛 UnsupportedOperationException 时降级为文本提示，不崩溃")
		void permissionButtonAppendUnsupportedKeepsTextFallback() {
			startPermissionTurn();
			transport.failAppendPermissionButton = true;

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_perm5");
			AskId askId = AskId.of("ask_perm5");

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_p"), "跑一下", now));
			emit(new TurnStarted(sessionId, TurnId.of("turn_p5"), PromptMessageId.of("msg_p"),
					AssistantMessageId.of("amsg_p5"), "main", null, now, null));
			emit(new PermissionAsked(sessionId, null, TurnId.of("turn_p5"), StepId.of("step_1"), askId,
					ToolCallId.of("call_x5"), "Bash", "{}", now));

			// 未崩溃且过程区仍保留文本提示行（降级路径被触发）
			assertThat(transport.appendedPermissionButtons).isEmpty();
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("⚠️ 等待权限确认：Bash"));
		}

		@Test
		@DisplayName("组件级权限按钮更新抛 UnsupportedOperationException 时聚合器降级为过程区文本")
		void permissionButtonUpdateUnsupportedFallsBackToProcessText() {
			startPermissionTurn();
			transport.failUpdatePermissionButton = true;

			Instant now = Instant.now();
			SessionId sessionId = SessionId.of("ses_perm6");
			AskId askId = AskId.of("ask_perm6");
			String callId = "call_x6";

			emit(new PromptAdmitted(sessionId, PromptMessageId.of("msg_p"), "跑一下", now));
			emit(new TurnStarted(sessionId, TurnId.of("turn_p6"), PromptMessageId.of("msg_p"),
					AssistantMessageId.of("amsg_p6"), "main", null, now, null));
			emit(new PermissionAsked(sessionId, null, TurnId.of("turn_p6"), StepId.of("step_1"), askId,
					ToolCallId.of(callId), "Bash", "{}", now));

			when(permissionService.resolvePermission(askId, PermissionEffect.ALLOW, false)).thenReturn(true);
			transport
				.click(LarkCardAction.permission(CHAT_ID, USER_ID, askId.value(), sessionId.value(), callId, "allow"));

			// 按钮更新组件级失败 -> 降级为过程区文本「✅ 已允许」，不崩溃
			assertThat(transport.patchedProcesses).anyMatch(p -> p.contains("✅ 已允许"));
			assertThat(transport.updatedPermissionButtons).isEmpty();
		}

	}

	/** 记录式假 transport：记录入站/卡片回调引用与出站调用（sendText/patchText/patchProcess），供测试驱动与断言。 */
	private static final class FakeTransport implements LarkTransport {

		private Consumer<LarkInboundMessage> messageCallback;

		private Function<LarkCardAction, Optional<LarkSwitchCardData>> cardActionCallback;

		private final List<String> guideChats = new ArrayList<>();

		private final List<LarkBindOption> guideOptions = new ArrayList<>();

		private final List<String> switchChats = new ArrayList<>();

		private final List<LarkSwitchCardData> switchCards = new ArrayList<>();

		/** 下拉联动回调返回的新切换卡数据（用于验证工作区切换后会话下拉跟随刷新）。 */
		private final List<LarkSwitchCardData> cardActionReturns = new ArrayList<>();

		private final List<String> errors = new ArrayList<>();

		private final List<String> sentTexts = new ArrayList<>();

		private final List<String> patchedTexts = new ArrayList<>();

		private final List<String> patchedProcesses = new ArrayList<>();

		private final List<String> patchedUserInputs = new ArrayList<>();

		private final List<String> appendedPermissionButtons = new ArrayList<>();

		private final List<String> updatedPermissionButtons = new ArrayList<>();

		private final List<String> appendedFileViewButtons = new ArrayList<>();

		private final List<String> sentFileViewContents = new ArrayList<>();

		/** 卡片内嵌图片记录（appendCardImage 成功时：cardId|path|displayName）。 */
		private final List<String> embeddedImages = new ArrayList<>();

		/** 组件级权限按钮新增是否抛 UnsupportedOperationException（默认关，用于测试文本兜底降级路径）。 */
		private boolean failAppendPermissionButton = false;

		/** 组件级权限按钮更新是否抛 UnsupportedOperationException（默认关，用于测试文本兜底降级路径）。 */
		private boolean failUpdatePermissionButton = false;

		private int sendTextCalls = 0;

		@Override
		public void start(Consumer<LarkInboundMessage> onMessage) {
			this.messageCallback = onMessage;
		}

		@Override
		public void setOnCardAction(Function<LarkCardAction, Optional<LarkSwitchCardData>> onCardAction) {
			this.cardActionCallback = onCardAction;
		}

		@Override
		public void stop() {
			// 忽略
		}

		@Override
		public String sendText(String chatId, String text) {
			sendTextCalls++;
			sentTexts.add(chatId + "|" + text);
			return "msg-" + sendTextCalls;
		}

		@Override
		public void patchText(String messageId, String text) {
			patchedTexts.add(messageId + "|" + text);
		}

		@Override
		public void patchProcess(String messageId, String processText) {
			patchedProcesses.add(messageId + "|" + processText);
		}

		@Override
		public void patchUserInput(String cardId, String userInput) {
			patchedUserInputs.add(cardId + "|" + userInput);
		}

		@Override
		public void sendError(String chatId, String text) {
			errors.add(chatId + "!" + text);
		}

		@Override
		public void sendBindGuideCard(String chatId, List<LarkBindOption> options) {
			guideChats.add(chatId);
			guideOptions.addAll(options);
		}

		@Override
		public String sendSwitchCard(String chatId, LarkSwitchCardData data) {
			switchChats.add(chatId);
			switchCards.add(data);
			return "card-" + switchCards.size();
		}

		@Override
		public String appendPermissionButton(String cardId, String callId, String tool, String askId,
				String sessionId) {
			if (failAppendPermissionButton) {
				throw new UnsupportedOperationException("CardKit cardElement.create 失败: fake");
			}
			appendedPermissionButtons.add(cardId + "|" + callId + "|" + tool + "|" + askId + "|" + sessionId);
			return "perm_" + callId;
		}

		@Override
		public void updatePermissionButton(String cardId, String elementId, boolean allowed) {
			if (failUpdatePermissionButton) {
				throw new UnsupportedOperationException("CardKit cardElement.update 失败: fake");
			}
			updatedPermissionButtons.add(cardId + "|" + elementId + "|" + allowed);
		}

		@Override
		public String appendFileViewButton(String cardId, String fileRef, String displayName) {
			appendedFileViewButtons.add(cardId + "|" + fileRef + "|" + displayName);
			return "file_" + fileRef;
		}

		@Override
		public void sendFileViewContent(String chatId, String path, String fileName) {
			sentFileViewContents.add(chatId + "|" + path + "|" + fileName);
		}

		@Override
		public String appendCardImage(String cardId, String path, String displayName) {
			// 图片内嵌记录；非图片（如 .txt）返回 null 触发降级到 sendFileViewContent，保持既有测试语义
			if (displayName != null && displayName.toLowerCase().endsWith(".png")) {
				embeddedImages.add(cardId + "|" + path + "|" + displayName);
				return "img_" + displayName;
			}
			return null;
		}

		/** 模拟收到一条入站消息（驱动 start 注册的消息回调）。 */
		void receive(LarkInboundMessage message) {
			if (messageCallback != null) {
				messageCallback.accept(message);
			}
		}

		/** 模拟用户点击卡片按钮（驱动 start 注册的卡片回调，动作类型由调用方决定），记录下拉联动返回的新卡数据。 */
		void click(LarkCardAction action) {
			if (cardActionCallback != null) {
				Optional<LarkSwitchCardData> returned = cardActionCallback.apply(action);
				returned.ifPresent(cardActionReturns::add);
			}
		}

	}

	/**
	 * 内存假绑定存储：记录「会话 -> 工作区（多项目 + active 指针）」与「(chat, workspace, user) -> session」绑定调用。
	 */
	private static final class FakeBindingStore implements LarkBindingStore {

		private final Map<String, ChatWorkspaceBindings> bindings = new HashMap<>();

		private final Map<String, Map<String, Map<String, String>>> sessions = new HashMap<>();

		private final List<String> boundCalls = new ArrayList<>();

		private final List<String> sessionBindCalls = new ArrayList<>();

		@Override
		public Optional<ChatWorkspaceBindings> workspaceBindingsForChat(String chatId) {
			return Optional.ofNullable(bindings.get(chatId));
		}

		@Override
		public void bindWorkspace(String chatId, String workspaceId, String directory, String name) {
			Map<String, ChatWorkspaceBindings.WorkspaceBinding> workspaces = new LinkedHashMap<>();
			ChatWorkspaceBindings existing = bindings.get(chatId);
			if (existing != null) {
				workspaces.putAll(existing.workspaces());
			}
			workspaces.put(workspaceId, new ChatWorkspaceBindings.WorkspaceBinding(directory, name));
			bindings.put(chatId, new ChatWorkspaceBindings(workspaceId, workspaces));
			boundCalls.add(chatId + "->" + workspaceId + ":" + directory + ":" + name);
		}

		@Override
		public void switchActiveWorkspace(String chatId, String workspaceId) {
			ChatWorkspaceBindings existing = bindings.get(chatId);
			bindings.put(chatId, new ChatWorkspaceBindings(workspaceId, existing.workspaces()));
		}

		@Override
		public Optional<String> directoryForChat(String chatId) {
			return Optional.ofNullable(bindings.get(chatId))
				.map(b -> b.directoryOf(b.activeWorkspaceId()))
				.flatMap(o -> o);
		}

		@Override
		public List<String> chatIdsForDirectory(String directory) {
			// 与生产实现对齐：仅匹配「激活工作区」指向该目录的会话
			return bindings.entrySet()
				.stream()
				.filter(e -> e.getValue()
					.directoryOf(e.getValue().activeWorkspaceId())
					.map(d -> directory.equals(d))
					.orElse(false))
				.map(Map.Entry::getKey)
				.toList();
		}

		@Override
		public Optional<String> sessionIdFor(String chatId, String workspaceId, String userId) {
			return Optional.ofNullable(sessions.getOrDefault(chatId, Map.of()).get(workspaceId))
				.map(m -> m.get(userId));
		}

		@Override
		public void bindSession(String chatId, String workspaceId, String userId, String sessionId) {
			sessions.computeIfAbsent(chatId, k -> new HashMap<>())
				.computeIfAbsent(workspaceId, k -> new HashMap<>())
				.put(userId, sessionId);
			sessionBindCalls.add(chatId + "->" + workspaceId + "->" + userId + "->" + sessionId);
		}

		/** 已绑定的工作区 ID 列表（按绑定顺序）。 */
		List<String> boundWorkspaces() {
			return bindings.get(CHAT_ID) != null ? List.copyOf(bindings.get(CHAT_ID).workspaces().keySet()) : List.of();
		}

		/** 当前激活工作区 ID。 */
		Optional<String> activeWorkspaceId() {
			return Optional.ofNullable(bindings.get(CHAT_ID)).map(ChatWorkspaceBindings::activeWorkspaceId);
		}

		/** 指定工作区绑定的项目目录。 */
		Optional<String> boundDirectory(String workspaceId) {
			return Optional.ofNullable(bindings.get(CHAT_ID)).flatMap(b -> b.directoryOf(workspaceId));
		}

		/** 会话绑定调用记录。 */
		List<String> sessionBindCalls() {
			return sessionBindCalls;
		}

	}

	/** 固定配置假存储（测试期间配置不变）。 */
	private static final class FakeConfigStore implements LarkConfigStore {

		private LarkConfig config;

		FakeConfigStore(LarkConfig config) {
			this.config = config;
		}

		@Override
		public LarkConfig current() {
			return config;
		}

		@Override
		public LarkConfig patchAndSave(Map<String, Object> patches) {
			return config;
		}

	}

}
