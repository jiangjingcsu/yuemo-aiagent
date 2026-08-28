package com.yuemo.ai.chat.starter.rebuild;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.yuemo.ai.chat.application.event.EventBus;
import com.yuemo.ai.chat.application.service.YuemoChatContextInitializerImpl;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.enums.SystemSectionKey;
import com.yuemo.ai.chat.domain.enums.UserSectionKey;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContext;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextDependencies;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.CompactionResult;
import com.yuemo.ai.chat.domain.model.chatcontext.ContextWindowInfo;
import com.yuemo.ai.chat.domain.model.chatcontext.PromptSection;
import com.yuemo.ai.chat.domain.model.chatcontext.ToolWhitelist;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;
import com.yuemo.ai.chat.domain.model.workspace.Workspace;
import com.yuemo.ai.chat.domain.model.workspace.WorkspaceId;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;
import com.yuemo.ai.chat.domain.port.repository.SessionRepository;
import com.yuemo.ai.chat.domain.port.repository.WorkspaceRepository;
import com.yuemo.ai.chat.infrastructure.persistence.SessionPathCache;
import com.yuemo.ai.chat.infrastructure.persistence.YuemoJsonlEventStore;
import com.yuemo.ai.chat.infrastructure.persistence.mapper.SessionEventMapper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 重启前后完整上下文一致性 —— 回归黄金套件（真实 JSON round-trip）。
 * <p>
 * <b>套件定位</b>：这是「重启消息重建一致性」的完整回归套件，单类承载，无 {@code @Nested}（项目 surefire 不 执行内置类测试，见
 * MessageStoreTest 历史根因）。套件由两条维度、共 3 个用例组成：
 * </p>
 * <ul>
 * <li><b>链路级（完整上下文指纹）</b>：{@link #noCompaction_runtimeEqualsRestart}（无压缩会话）、
 * {@link #withCompaction_runtimeEqualsRestart}（有压缩会话）—— 验证
 * {@code ChatContext.contextMessages()} 在<b>运行时逐事件投影</b>与<b>重启 replayHistory
 * 重建</b>两路径下产出完全一致</li>
 * <li><b>mapper 级（事件字段保真）</b>：{@link #mapperRoundTrip_preservesEventFieldsExactly} ——
 * 验证事件 经真实 JSONL 写盘→读回反序列化后，各业务字段与原始值逐字段一致</li>
 * </ul>
 * <p>
 * <b>共同目标</b>：验证「发给 LLM 的完整上下文」（system 段 + rules/user 段 + MessageStore 消息历史 + 动态附件）
 * 在<b>重启前</b>与<b>重启后</b>两条真实装配路径下产出完全一致，且事件<b>真实经过 JSONL 序列化/反序列化
 * round-trip</b>（含数值类型、Instant、嵌套 Map 的字节级往返）。
 * </p>
 * <p>
 * <b>与内存版用例的差异</b>：本套件直接装配真实的 {@link YuemoJsonlEventStore}（infra 层）+ 真实的
 * {@link SessionEventMapper}（{@code ObjectMapper} 序列化信封为 jsonl 行 + 反序列化回信封），落盘到
 * {@code @TempDir} 临时目录，完整覆盖「事件对象 → JSON 字符串 → 磁盘 → 读回 → 事件对象」的真实持久化链路。
 * </p>
 * <p>
 * <b>运行机制</b>：
 * </p>
 * <ol>
 * <li>用 {@link JsonMapper} 构造项目统一的 ObjectMapper，装配真实 SessionPathCache/mock
 * WorkspaceRepository，得到可写临时目录的真实 {@link YuemoJsonlEventStore}；</li>
 * <li>事件经 {@code store.append} 真实落盘（分配真实递增 seq，jsonl 追加写），返回的信封喂给「运行时」独立
 * {@link ChatContext}（sourceEventSeq 与磁盘 seq 对齐）；</li>
 * <li>压缩时由 ChatContext 内部经注入的「录制 EventPublisher」把 {@link CompactionEnded} 追加回同一真实
 * store（对齐后端 EventBus → EventStore 落盘链路）；</li>
 * <li>「重启」用<b>同一个真实 store</b> new {@link YuemoChatContextInitializerImpl} 走
 * {@code replayHistory}（{@code loadAfter} 真实读文件反序列化）重建。</li>
 * </ol>
 * <p>
 * 《运行报告》：{@code docs/reports/2026-08-20-chat-context-rebuild-regression.md}
 * </p>
 * <p>
 * ponytail: 为聚焦 round-trip 链路本身，Workstore 路径解析（SessionPathCache）与 workspace 的 cwd 反查用
 * mock 桩替——jsonl 序列化/反序列化是真实执行的，路径查找不是 round-trip 的观测对象。
 * </p>
 */
@DisplayName("重启前后完整上下文一致性 —— 真实 JSON round-trip（回归黄金套件）")
class JsonlRoundTripRebuildConsistencyTest {

	private static final Instant T1 = Instant.parse("2026-07-26T03:36:01Z");

	private static final SessionId SESSION_ID = SessionId.of("ses_golden");

	private static final TurnId TURN_1 = TurnId.of("turn_golden_1");

	private static final TurnId TURN_2 = TurnId.of("turn_golden_2");

	/** 压缩摘要文本（mock 压缩内核固定返回） */
	private static final String SUMMARY = "这是压缩后的历史摘要正文。";

	/** 项目统一 ObjectMapper（JsonMapper 3.x，与 SessionEventMapper 序列化一致） */
	private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

	// ============ 链路级 ①：无压缩会话 ============

	@Test
	@DisplayName("[链路级] 无压缩会话：运行时逐步投影 与 重启 replayHistory 重建指纹一致")
	void noCompaction_runtimeEqualsRestart(@TempDir Path tmpDir) {
		JsonlStoreFixture f = new JsonlStoreFixture(tmpDir);
		ChatContext runtime = f.newRuntimeContext();

		List<EventEnvelope> events = f.append(prompted(TURN_1, "msg_u1", "帮我分析一下项目结构"),
				textEnded(TURN_1, "step_1", "txt_1", "好的，我先看下目录结构。"),
				toolStarted(TURN_1, "step_2", "call_1", "bash", Map.of("cmd", "ls")),
				toolSuccess(TURN_1, "step_2", "call_1", "bash", "src/\npom.xml"), prompted(TURN_2, "msg_u2", "继续总结"),
				textEnded(TURN_2, "step_3", "txt_2", "总结如下：……"));
		runtime.applyEvents(events);

		assertThat(toFingerprint(runtime.contextMessages()))
			.isEqualTo(toFingerprint(f.newRestartedContext().contextMessages()));
	}

	// ============ 链路级 ②：有压缩会话 ============

	@Test
	@DisplayName("[链路级] 有压缩会话：运行时压缩重组 与 重启摘要基线+回放重建指纹一致")
	void withCompaction_runtimeEqualsRestart(@TempDir Path tmpDir) {
		JsonlStoreFixture f = new JsonlStoreFixture(tmpDir);
		ChatContext runtime = f.newRuntimeContext(2);

		List<EventEnvelope> pre = f.append(prompted(TURN_1, "msg_u1", "帮我分析一下项目结构"),
				textEnded(TURN_1, "step_1", "txt_1", "好的，我先看下目录结构。"),
				toolStarted(TURN_1, "step_2", "call_1", "bash", Map.of("cmd", "ls")),
				toolSuccess(TURN_1, "step_2", "call_1", "bash", "src/\npom.xml"));
		runtime.applyEvents(pre);
		boolean compacted = runtime.compactManually(CompactionId.of("cmsg_golden"), TURN_2, null, null, tmpDir);
		assertThat(compacted).isTrue();
		assertThat(f.containsCompactionEnded()).isTrue();

		runtime
			.applyEvents(f.append(prompted(TURN_2, "msg_u2", "继续总结"), textEnded(TURN_2, "step_3", "txt_2", "总结如下：……")));

		assertThat(toFingerprint(f.newRestartedContext().contextMessages()))
			.isEqualTo(toFingerprint(runtime.contextMessages()));
	}

	// ============ mapper 级 ③：事件字段保真 ============

	@Test
	@DisplayName("[mapper级] 事件经真实 JSONL 写盘→读回反序列化后，各事件业务字段与原始值完全一致")
	void mapperRoundTrip_preservesEventFieldsExactly(@TempDir Path tmpDir) {
		JsonlStoreFixture f = new JsonlStoreFixture(tmpDir);

		// 覆盖本用例关心的全部事件类型：Prompted/TextEnded/ToolStarted/ToolSuccess/CompactionEnded
		List<EventEnvelope> written = f.append(prompted(TURN_1, "msg_u1", "帮我分析一下项目结构"),
				textEnded(TURN_1, "step_1", "txt_1", "好的，我先看下目录结构。"),
				toolStarted(TURN_1, "step_2", "call_1", "bash", Map.of("cmd", "ls")),
				toolSuccess(TURN_1, "step_2", "call_1", "bash", "src/\npom.xml"), new CompactionEnded(SESSION_ID,
						TURN_2, StepId.of("step_2"), CompactionId.of("cmsg_golden"), "auto", SUMMARY, 3L, T1));

		// 真实读盘反序列化
		List<EventEnvelope> readBack = f.loadAll();

		assertThat(readBack).hasSameSizeAs(written);
		for (int i = 0; i < written.size(); i++) {
			EventEnvelope w = written.get(i);
			EventEnvelope r = readBack.get(i);
			// seq/type/workspaceId 由信封层保证；核心是 data（SessionEvent 业务字段）经 round-trip 无失真
			assertThat(r.seq()).isEqualTo(w.seq());
			assertThat(r.type()).isEqualTo(w.type());
			assertThat(r.data()).isEqualTo(w.data());
		}
	}

	// ============ 装配 ============

	/**
	 * 真实 JSONL 事件流的测试夹具：封装临时目录 + 真实 YuemoJsonlEventStore + 录制 EventPublisher。
	 */
	private static final class JsonlStoreFixture {

		private final YuemoJsonlEventStore store;

		private final EventPublisher recordingPublisher;

		private final WorkspaceRepository workspaceRepository = mock(WorkspaceRepository.class);

		private final SessionPathCache sessionPathCache = mock(SessionPathCache.class);

		private final WorkspaceId workspaceId;

		JsonlStoreFixture(Path tmpDir) {
			// cwd 用临时目录下的子目录，真实落盘到磁盘
			Path cwd = tmpDir.resolve("proj");
			Workspace workspace = Workspace.create("测试工作区", cwd);
			this.workspaceId = workspace.id();
			when(workspaceRepository.findById(workspaceId)).thenReturn(Optional.of(workspace));

			// 路径解析路径（sessionPathCache/lookupWorkspaceId/cwdOf）用桩替，jsonl 序列化是真实的
			when(sessionPathCache.lookupWorkspaceId(any())).thenReturn(workspaceId);
			when(sessionPathCache.lookupParentSessionId(any())).thenReturn(null);

			SessionEventMapper eventMapper = new SessionEventMapper(OBJECT_MAPPER);
			this.store = new YuemoJsonlEventStore(eventMapper, sessionPathCache, workspaceRepository);

			// 录制 EventPublisher：ChatContext 内部发布的事件（CompactionEnded）追加回同一真实 store
			this.recordingPublisher = mock(EventPublisher.class);
			doAnswer(inv -> {
				SessionEvent event = inv.getArgument(0);
				this.store.append(SESSION_ID, List.of(event));
				return null;
			}).when(recordingPublisher).publish(any(), any());
		}

		/** 真实落盘若干事件，返回带真实 seq 的信封（供运行时 applyEvents，sourceEventSeq 与磁盘 seq 对齐）。 */
		List<EventEnvelope> append(SessionEvent... toAppend) {
			return store.append(SESSION_ID, List.of(toAppend));
		}

		boolean containsCompactionEnded() {
			return store.loadAfter(SESSION_ID, 0L)
				.stream()
				.map(EventEnvelope::data)
				.anyMatch(CompactionEnded.class::isInstance);
		}

		/** 真实读盘全部事件（反序列化后的信封列表，seq 递增）。 */
		List<EventEnvelope> loadAll() {
			return store.loadAfter(SESSION_ID, 0L);
		}

		/** 运行时 ChatContext（注入录制 publisher；recentCount&lt;=0 表示无压缩）。 */
		ChatContext newRuntimeContext() {
			return newRuntimeContext(-1);
		}

		ChatContext newRuntimeContext(int recentCount) {
			return buildContext(createCompactor(recentCount), recordingPublisher);
		}

		/**
		 * 重启 ChatContext：同一真实 store + 真实 YuemoChatContextInitializerImpl 走 replayHistory。
		 */
		ChatContext newRestartedContext() {
			EventBus eventBus = mock(EventBus.class);
			SessionRepository repository = mock(SessionRepository.class);
			YuemoChatContextInitializerImpl initializer = new YuemoChatContextInitializerImpl(store, repository,
					eventBus);
			ChatContext ctx = buildContext(createCompactor(-1), mock(EventPublisher.class));
			initializer.initialize(ctx, SESSION_ID);
			return ctx;
		}

		private ChatContext buildContext(ContextCompactor compactor, EventPublisher eventPublisher) {
			List<PromptSection> system = List.of(new PromptSection(SystemSectionKey.AGENT_PROMPT, "你是一名资深软件工程师。"));
			List<PromptSection> user = List
				.of(new PromptSection(UserSectionKey.RULES, "<rules>\n- 中文注释\n- record 优先\n</rules>"));
			ToolWhitelist whitelist = ToolWhitelist.whitelist(Set.of("bash"));
			List<ToolDefinition> tools = List
				.of(new ToolDefinition("bash", "执行 shell 命令", "{\"cmd\":{\"type\":\"string\"}}"));
			Set<String> fixed = Set.of("bash");
			Set<String> dynamic = Set.of();
			// 用真实 ObjectMapper 序列化工具入参/结构化数据，使 round-trip 覆盖到数值/类型保真
			Function<Map<String, Object>, String> inputSer = m -> writeJson(m);
			Function<Object, String> structuredSer = JsonlRoundTripRebuildConsistencyTest::writeJson;
			TokenEstimatorPort tokenEstimator = t -> t == null ? 0 : t.length();

			ChatContextDependencies deps = new ChatContextDependencies(SESSION_ID, system, user, whitelist, tools,
					fixed, dynamic, inputSer, structuredSer, compactor, tokenEstimator, eventPublisher, null);
			return ChatContext.create(deps);
		}

		private ContextCompactor createCompactor(int recentCount) {
			ContextCompactor compactor = mock(ContextCompactor.class);
			ContextWindowInfo window = new ContextWindowInfo(100_000, 16_000, 84_000, 60_000, 80_000, 92_000, 2,
					20_000);
			when(compactor.contextWindow(any())).thenReturn(window);
			when(compactor.tokenThreshold(any())).thenReturn(80_000L);
			when(compactor.warningThreshold(any())).thenReturn(60_000L);
			when(compactor.applyToolResultBudget(any(), any(), any()))
				.thenReturn(new ContextCompactor.ToolResultBudgetResult(Map.of(), Set.of()));
			when(compactor.microcompact(any())).thenReturn(Set.of());
			if (recentCount > 0) {
				when(compactor.compact(any(), eq(CompactionReason.MANUAL), any())).thenAnswer(inv -> {
					List<ChatContextMessage> messages = inv.getArgument(0);
					int from = Math.max(0, messages.size() - recentCount);
					return new CompactionResult(SUMMARY, messages.subList(from, messages.size()), 100);
				});
			}
			else {
				when(compactor.compact(any(), eq(CompactionReason.MANUAL), any()))
					.thenReturn(new CompactionResult(SUMMARY, List.of(), 0));
			}
			return compactor;
		}

	}

	// ============ 辅助 ============

	/** 用项目统一 ObjectMapper 序列化（Map / Object → JSON 字符串），序列化失败抛 IllegalStateException。 */
	private static String writeJson(Object value) {
		try {
			return OBJECT_MAPPER.writeValueAsString(value);
		}
		catch (Exception e) {
			throw new IllegalStateException("JSON 序列化失败", e);
		}
	}

	/** 将 contextMessages() 转成与 LLM 视图语义对齐的逐条指纹。 */
	private static List<String> toFingerprint(List<ChatContextMessage> messages) {
		List<String> fp = new ArrayList<>();
		for (ChatContextMessage m : messages) {
			StringBuilder sb = new StringBuilder();
			sb.append("role=").append(m.role().name());
			sb.append("|text=").append(m.text());
			if (m.toolCalls() != null) {
				for (var tc : m.toolCalls()) {
					sb.append("|call=").append(tc.name()).append(':').append(tc.arguments());
				}
			}
			if (m.toolResponses() != null) {
				for (var tr : m.toolResponses()) {
					sb.append("|resp=").append(tr.name()).append(':').append(tr.responseData());
				}
			}
			fp.add(sb.toString());
		}
		return fp;
	}

	// ============ 事件构造 ============

	private static Prompted prompted(TurnId turn, String msgId, String text) {
		return Prompted.of(SESSION_ID, turn, PromptMessageId.of(msgId), text, T1);
	}

	private static TextEnded textEnded(TurnId turn, String step, String txtId, String text) {
		return new TextEnded(SESSION_ID, turn, StepId.of(step), TextId.of(txtId), text, T1);
	}

	private static ToolStarted toolStarted(TurnId turn, String step, String callId, String tool,
			Map<String, Object> input) {
		return new ToolStarted(SESSION_ID, turn, StepId.of(step), ToolCallId.of(callId), tool, input, null, T1);
	}

	private static ToolSuccess toolSuccess(TurnId turn, String step, String callId, String tool, String resultText) {
		return new ToolSuccess(SESSION_ID, turn, StepId.of(step), ToolCallId.of(callId), tool,
				new ToolResult(null, List.<ToolContent>of(new ToolTextContent(resultText)), List.of()), null, T1);
	}

}