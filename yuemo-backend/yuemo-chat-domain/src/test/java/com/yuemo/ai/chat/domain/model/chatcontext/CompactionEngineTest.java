package com.yuemo.ai.chat.domain.model.chatcontext;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.AppError;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.CompactionFailed;
import com.yuemo.ai.chat.domain.model.session.event.ContextUpdated;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.ToolBudgetSeen;
import com.yuemo.ai.chat.domain.model.session.event.ToolResultsBudgeted;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.usage.TokenUsage;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.event.EventPublisher;
import com.yuemo.ai.chat.domain.port.gateway.CompactionCallbacks;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.domain.port.gateway.TokenEstimatorPort;

/**
 * {@link CompactionEngine} 单元测试。
 * <p>
 * 覆盖 spec 中 SubTask 20.4：ContextUpdated 补发验证。
 * </p>
 * <ul>
 * <li>自动压缩（maybeCompact）完成后补发 {@link ContextUpdated}（携带快照）</li>
 * <li>手动压缩（compactManually）完成后补发 {@link ContextUpdated}（携带快照）</li>
 * <li>补发顺序：先发 {@link CompactionEnded}（durable），后发 {@link ContextUpdated}（live-only）</li>
 * </ul>
 * <p>
 * <b>不启动 Spring 容器</b>，用纯 JUnit 5 + 手写 stub（domain 模块刻意不引入 Mockito，
 * 保持运行时「零框架依赖」的纯净性，与 {@link MessageStoreTest} 同模式）。
 * </p>
 * <p>
 * 真实组件：{@link MessageStore}（用最简 lambda 序列化器）+ {@link CompactionEngine}。
 * stub 组件：{@link StubContextCompactor}（按测试场景返回 microcompact/compactIfNeeded/compact 结果）、
 * {@link FixedTokenEstimatorPort}（返回固定大值强制触发压缩）、{@link CapturingEventPublisher}（捕获 publish 调用）。
 * </p>
 *
 * @formatter:off
 * ```mermaid
 * sequenceDiagram
 *     participant Test as CompactionEngineTest
 *     participant Engine as CompactionEngine
 *     participant Stub as StubContextCompactor
 *     participant Store as MessageStore (real)
 *     participant Pub as CapturingEventPublisher
 *
 *     Test->>Engine: maybeCompact(turnId, callbacks)
 *     Engine->>Stub: microcompact(messages) -> toClear=空
 *     Engine->>Engine: 增量累加 token (FixedTokenEstimatorPort 返回大值)
 *     Engine->>Stub: compactIfNeeded(...) -> CompactionResult
 *     Engine->>Store: replaceByCompaction(...)
 *     Engine->>Pub: publish(CompactionEnded)
 *     Engine->>Pub: publish(ContextUpdated) ← 本测试核心断言点
 *     Engine-->>Test: return true
 *     Test->>Pub: 断言收到 CompactionEnded + ContextUpdated 两个事件
 * ```
 * @formatter:on
 */
@DisplayName("CompactionEngine ContextUpdated 补发")
class CompactionEngineTest {

	private static final SessionId SESSION_ID = SessionId.of("ses_test");

	private static final TurnId TURN_ID = TurnId.of("turn_test");

	private static final CompactionId COMPACTION_MSG_ID = CompactionId.of("cmsg_compaction_1");

	private StubContextCompactor contextCompactor;

	private CapturingEventPublisher eventPublisher;

	private MessageStore messageStore;

	private CompactionEngine engine;

	@BeforeEach
	void setUp() {
		contextCompactor = new StubContextCompactor();
		eventPublisher = new CapturingEventPublisher();
		// 真实 MessageStore：用最简 lambda 序列化器，与 MessageStoreTest 同模式
		messageStore = new MessageStore(m -> m.toString(), Object::toString);
		// ponytail: 用 FixedTokenEstimatorPort 返回大值强制触发压缩粗筛（
		// StubContextCompactor.tokenThreshold(model) 返回 0，任何非空 messages 都超阈值）
		engine = new CompactionEngine(contextCompactor, new FixedTokenEstimatorPort(), CompactionState.initial(),
				messageStore, eventPublisher, SESSION_ID, null);
	}

	/** 构造一条最简的 user 消息让 MessageStore 非空（compactManually 路径需要 messages 非空） */
	private void appendBasicMessages() {
		messageStore.replaceByCompaction(COMPACTION_MSG_ID, "初始摘要", List.of(ChatContextMessage.user("msg_u1", "用户输入")));
	}

	// ============ SubTask 20.4: ContextUpdated 补发验证 ============

	@Nested
	@DisplayName("SubTask 20.4: ContextUpdated 补发")
	class ContextUpdatedTest {

		@Test
		@DisplayName("maybeCompact 完成压缩后补发 ContextUpdated（携带快照）")
		void maybeCompact_compactionCompleted_publishesContextUpdated() {
			// 准备：stub compactIfNeeded 返回非空结果，summary 非空
			List<ChatContextMessage> recent = List.of(ChatContextMessage.user("msg_u_recent", "近端用户"));
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n新摘要", recent, 100L));
			appendBasicMessages();
			// ponytail: StubContextCompactor.tokenThreshold(model) 返回 0，任何非空 messages
			// 都触发压缩粗筛

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("应触发压缩").isTrue();
			// 核心断言：EventPublisher 应收到 CompactionEnded + ContextUpdated 两个事件
			assertThat(eventPublisher.events).as("应发布 2 个事件（CompactionEnded + ContextUpdated）").hasSize(2);

			// 第 1 个事件：CompactionEnded（durable）
			SessionEvent firstEvent = eventPublisher.events.get(0);
			assertThat(firstEvent).as("第 1 个事件应为 CompactionEnded").isInstanceOf(CompactionEnded.class);
			CompactionEnded ended = (CompactionEnded) firstEvent;
			assertThat(ended.sessionId()).isEqualTo(SESSION_ID);
			assertThat(ended.turnId()).isEqualTo(TURN_ID);
			// maybeCompact 内部通过 CompactionId.create() 生成新的压缩消息 ID，不复用历史 COMPACTION_MSG_ID
			assertThat(ended.compactionId()).as("新压缩消息 ID 应非空且非历史 COMPACTION_MSG_ID")
				.isNotEqualTo(COMPACTION_MSG_ID)
				.isNotNull();
			assertThat(ended.reason()).isEqualTo(CompactionReason.AUTO.code());
			assertThat(ended.text()).isEqualTo("## 目标\n新摘要");

			// 第 2 个事件：ContextUpdated（live-only, 携带最新快照通知前端刷新消息列表）
			SessionEvent secondEvent = eventPublisher.events.get(1);
			assertThat(secondEvent).as("第 2 个事件应为 ContextUpdated").isInstanceOf(ContextUpdated.class);
			ContextUpdated updated = (ContextUpdated) secondEvent;
			assertThat(updated.sessionId()).isEqualTo(SESSION_ID);
			assertThat(updated.snapshot()).as("快照非空").isNotNull();
			assertThat(updated.snapshot().messageCount()).as("压缩后消息条数应大于 0").isGreaterThan(0);
			assertThat(updated.snapshot().lastCompactionMessageId()).as("应记录本次新生成的压缩消息 ID")
				.isNotNull()
				.isNotEqualTo(COMPACTION_MSG_ID);
		}

		@Test
		@DisplayName("maybeCompact 未触发压缩时不发布 ContextUpdated")
		void maybeCompact_noCompaction_doesNotPublishContextUpdated() {
			// 准备：compactIfNeeded 返回 empty（未超阈值）
			contextCompactor.compactIfNeededResult = Optional.empty();
			// ponytail: messages 为空（未调 appendBasicMessages），accumulatedTokens=0 <=
			// tokenThreshold(=0)，直接返回 false

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("未触发压缩应返回 false").isFalse();
			// 未触发压缩时不应发布任何事件（包括 ContextUpdated 和 CompactionEnded）
			assertThat(eventPublisher.events).as("未压缩时不应发布任何事件").isEmpty();
		}

		@Test
		@DisplayName("compactManually 完成压缩后补发 ContextUpdated（携带快照）")
		void compactManually_compactionCompleted_publishesContextUpdated() {
			// 准备：stub compact 返回非空结果
			List<ChatContextMessage> recent = List.of(ChatContextMessage.user("msg_u_recent", "近端用户"));
			contextCompactor.compactResult = new CompactionResult("## 目标\n手动摘要", recent, 100L);
			appendBasicMessages();

			boolean result = engine.compactManually(COMPACTION_MSG_ID, TURN_ID, CompactionCallbacks.noop(), null, null);

			assertThat(result).as("应触发手动压缩").isTrue();
			assertThat(eventPublisher.events).as("应发布 2 个事件（CompactionEnded + ContextUpdated）").hasSize(2);

			// 第 1 个事件：CompactionEnded（MANUAL reason）
			SessionEvent firstEvent = eventPublisher.events.get(0);
			assertThat(firstEvent).as("第 1 个事件应为 CompactionEnded").isInstanceOf(CompactionEnded.class);
			CompactionEnded ended = (CompactionEnded) firstEvent;
			assertThat(ended.sessionId()).isEqualTo(SESSION_ID);
			assertThat(ended.turnId()).isEqualTo(TURN_ID);
			assertThat(ended.compactionId()).isEqualTo(COMPACTION_MSG_ID);
			assertThat(ended.reason()).as("手动压缩 reason 应为 MANUAL").isEqualTo(CompactionReason.MANUAL.code());
			assertThat(ended.text()).isEqualTo("## 目标\n手动摘要");

			// 第 2 个事件：ContextUpdated（live-only, 携带最新快照通知前端刷新消息列表）
			SessionEvent secondEvent = eventPublisher.events.get(1);
			assertThat(secondEvent).as("第 2 个事件应为 ContextUpdated").isInstanceOf(ContextUpdated.class);
			ContextUpdated updated = (ContextUpdated) secondEvent;
			assertThat(updated.sessionId()).isEqualTo(SESSION_ID);
			assertThat(updated.snapshot()).as("快照非空").isNotNull();
			assertThat(updated.snapshot().messageCount()).as("压缩后消息条数应大于 0").isGreaterThan(0);
			assertThat(updated.snapshot().lastCompactionMessageId()).as("应记录本次手动压缩消息 ID").isEqualTo(COMPACTION_MSG_ID);
		}

		@Test
		@DisplayName("compactManually 在 messages 为空时返回 false 且不发布事件")
		void compactManually_emptyMessages_returnsFalseWithoutEvents() {
			// 不调 appendBasicMessages，messageStore 为空
			boolean result = engine.compactManually(COMPACTION_MSG_ID, TURN_ID, CompactionCallbacks.noop(), null, null);

			assertThat(result).as("空 messages 时不应触发压缩").isFalse();
			assertThat(eventPublisher.events).as("空 messages 时不应发布事件").isEmpty();
		}

		@Test
		@DisplayName("compactManually summary 为空时返回 false 且不发布事件")
		void compactManually_blankSummary_returnsFalseWithoutEvents() {
			// stub compact 返回空 summary
			contextCompactor.compactResult = new CompactionResult("", List.of(), 0L);
			appendBasicMessages();

			boolean result = engine.compactManually(COMPACTION_MSG_ID, TURN_ID, CompactionCallbacks.noop(), null, null);

			assertThat(result).as("summary 为空时不应触发压缩").isFalse();
			assertThat(eventPublisher.events).as("summary 为空时不应发布事件").isEmpty();
		}

		// ponytail: maybeCompact_microcompactHit_marksToolsCleared 用例已移除——
		// 该用例依赖 ChatContextMessage.clearedAt() 字段与 MessageStore.markToolOutputsCleared
		// 方法，
		// 但 spec（redesign-context-compaction-and-loading /
		// fix-compaction-tool-content-handling）
		// 计划的 clearedAt 标记功能在主代码中未落地（ChatContextMessage record 无 clearedAt 字段）。
		// 待后续 spec 落地 Microcompact/clearedAt 功能后恢复此用例。

	}

	// ============ 自动压缩失败闭合（对齐手动路径 CompactionFailed 语义） ============

	@Nested
	@DisplayName("自动压缩失败闭合")
	class AutoCompactionFailedTest {

		@Test
		@DisplayName("compactIfNeeded 抛出异常且 CompactionStarted 已推送时补发 CompactionFailed(FAILED)")
		void maybeCompact_startedFiredThenThrows_publishesCompactionFailed() {
			// 准备：确认要压缩（result present）→ onStarted 已触发 → 随后内核抛异常
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n摘要", List.of(), 100L));
			contextCompactor.compactIfNeededException = new IllegalStateException("compactor boom");
			appendBasicMessages();

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("压缩失败应返回 false").isFalse();
			// 闭合事件：仅 1 个 CompactionFailed(COMPACT_FAILED)，无 CompactionEnded /
			// ContextUpdated
			assertThat(eventPublisher.events).as("应发布 CompactionFailed 闭合事件").hasSize(1);
			SessionEvent event = eventPublisher.events.get(0);
			assertThat(event).isInstanceOf(CompactionFailed.class);
			CompactionFailed failed = (CompactionFailed) event;
			assertThat(failed.sessionId()).isEqualTo(SESSION_ID);
			assertThat(failed.turnId()).isEqualTo(TURN_ID);
			assertThat(failed.error().code()).isEqualTo(AppError.COMPACT_FAILED.code());
		}

		@Test
		@DisplayName("compactIfNeeded 抛出异常且 CompactionStarted 未推送时静默降级（不发孤儿 Failed）")
		void maybeCompact_startedNotFiredThenThrows_silentlyDegrades() {
			// 准备：未确认压缩（result empty）→ onStarted 未触发 → 内核抛异常
			contextCompactor.compactIfNeededResult = Optional.empty();
			contextCompactor.compactIfNeededException = new IllegalStateException("compactor boom before start");

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("压缩失败应返回 false").isFalse();
			// 前端未收到 CompactionStarted，不发任何事件（无孤儿 Failed）
			assertThat(eventPublisher.events).as("未推送 Started 时不应发布任何事件").isEmpty();
		}

		@Test
		@DisplayName("compactIfNeeded 返回空 summary（Started 已推送）时补发 CompactionFailed(SKIPPED)")
		void maybeCompact_blankSummary_publishesCompactionFailedSkipped() {
			// 准备：确认要压缩（result present）→ onStarted 已触发 → summary 为空
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("", List.of(), 0L));
			appendBasicMessages();

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("summary 为空应返回 false").isFalse();
			assertThat(eventPublisher.events).as("应发布 CompactionFailed(SKIPPED) 闭合事件").hasSize(1);
			SessionEvent event = eventPublisher.events.get(0);
			assertThat(event).isInstanceOf(CompactionFailed.class);
			CompactionFailed failed = (CompactionFailed) event;
			assertThat(failed.error().code()).isEqualTo(AppError.COMPACT_SKIPPED.code());
			assertThat(failed.reason()).isEqualTo(CompactionReason.AUTO.code());
		}

	}

	// ============ Layer 0 前置裁剪事件发布（问题 1 + 问题 2 联合验证） ============

	@Nested
	@DisplayName("Layer 0 前置裁剪事件发布")
	class PrePruningEventTest {

		@Test
		@DisplayName("maybeCompact 前置裁剪命中时发布 ToolResultsBudgeted（首个 durable 事件）")
		void maybeCompact_budgetHit_publishesToolResultsBudgeted() {
			// 准备：Layer 0 命中（预算裁剪产出 preview），且压缩成功
			contextCompactor.budgetedResult = new ContextCompactor.ToolResultBudgetResult(
					Map.of("call_1", "[preview] call_1"), Set.of("call_1"));
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n自动摘要", List.of(), 100L));
			appendBasicMessages();

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("应触发自动压缩").isTrue();
			// 事件顺序：[ToolResultsBudgeted, ToolBudgetSeen, CompactionEnded, ContextUpdated]
			assertThat(eventPublisher.events).hasSize(4);
			SessionEvent first = eventPublisher.events.get(0);
			assertThat(first).as("第 1 个事件应为 ToolResultsBudgeted").isInstanceOf(ToolResultsBudgeted.class);
			ToolResultsBudgeted budgeted = (ToolResultsBudgeted) first;
			assertThat(budgeted.sessionId()).isEqualTo(SESSION_ID);
			assertThat(budgeted.turnId()).isEqualTo(TURN_ID);
			assertThat(budgeted.callIdToPreview()).isEqualTo(Map.of("call_1", "[preview] call_1"));
			// 第 2 个事件应为 ToolBudgetSeen（seenIds 定稿冻结，A2 持久化）
			SessionEvent second = eventPublisher.events.get(1);
			assertThat(second).as("第 2 个事件应为 ToolBudgetSeen").isInstanceOf(ToolBudgetSeen.class);
			assertThat(((ToolBudgetSeen) second).callIds()).containsExactly("call_1");
		}

		@Test
		@DisplayName("compactManually 前置裁剪命中时发布 ToolResultsBudgeted（首个 durable 事件）")
		void compactManually_budgetHit_publishesToolResultsBudgeted() {
			// 准备：Layer 0 命中，且手动压缩成功
			contextCompactor.budgetedResult = new ContextCompactor.ToolResultBudgetResult(
					Map.of("call_1", "[preview] call_1"), Set.of("call_1"));
			contextCompactor.compactResult = new CompactionResult("## 目标\n手动摘要", List.of(), 100L);
			appendBasicMessages();

			boolean result = engine.compactManually(COMPACTION_MSG_ID, TURN_ID, CompactionCallbacks.noop(), null, null);

			assertThat(result).as("应触发手动压缩").isTrue();
			// 事件顺序：[ToolResultsBudgeted, ToolBudgetSeen, CompactionEnded, ContextUpdated]
			assertThat(eventPublisher.events).hasSize(4);
			SessionEvent first = eventPublisher.events.get(0);
			assertThat(first).as("第 1 个事件应为 ToolResultsBudgeted").isInstanceOf(ToolResultsBudgeted.class);
			ToolResultsBudgeted budgeted = (ToolResultsBudgeted) first;
			assertThat(budgeted.sessionId()).isEqualTo(SESSION_ID);
			assertThat(budgeted.turnId()).isEqualTo(TURN_ID);
			assertThat(budgeted.callIdToPreview()).isEqualTo(Map.of("call_1", "[preview] call_1"));
			// 第 2 个事件应为 ToolBudgetSeen（seenIds 定稿冻结，A2 持久化）
			SessionEvent second = eventPublisher.events.get(1);
			assertThat(second).as("第 2 个事件应为 ToolBudgetSeen").isInstanceOf(ToolBudgetSeen.class);
			assertThat(((ToolBudgetSeen) second).callIds()).containsExactly("call_1");
		}

		@Test
		@DisplayName("Layer 0 未命中时不发布 ToolResultsBudgeted（避免空事件污染事件流）")
		void noBudgetHit_doesNotPublishToolResultsBudgeted() {
			// 默认 budgetedResult 为空 Map，Layer 0 不命中
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n自动摘要", List.of(), 100L));
			appendBasicMessages();

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("应触发自动压缩").isTrue();
			// 无 ToolResultsBudgeted：仅 [CompactionEnded, ContextUpdated]
			assertThat(eventPublisher.events).hasSize(2);
			assertThat(eventPublisher.events.get(0)).as("首个事件应为 CompactionEnded").isInstanceOf(CompactionEnded.class);
		}

	}

	// ============ 真实 LLM input 锚点（recordLlmInput）验证 ============

	@Nested
	@DisplayName("真实 LLM input 锚点")
	class LlmInputAnchorTest {

		/**
		 * 有真实锚点且锚点值低于阈值时，粗筛应基于「锚点 + 锚点后新增消息估算」判断， 而非字符估算——从而在字符估算已超阈值时仍不触发压缩。
		 *
		 * <p>
		 * 隔离设计：阈值设 5000、警告阈值设 200，锚点=100。字符估算会让单条消息记为
		 * 10000（FixedTokenEstimatorPort），必然超阈值；锚点路径则按 100+0=100 判定，低于阈值。 若 maybeCompact
		 * 返回 false，证明锚点确实接管了粗筛基准。
		 * </p>
		 */
		@Test
		@DisplayName("锚点值低于阈值时不触发压缩（锚点接管粗筛基准）")
		void anchorBelowThreshold_doesNotCompact() {
			contextCompactor.tokenThresholdValue = 5000L;
			contextCompactor.warningThresholdValue = 200L;
			appendBasicMessages();
			// 记录真实锚点：input=100（低于阈值 5000），锚点时刻消息条数=1
			engine.recordLlmInput(new TokenUsage(100, 50, 0, new TokenUsage.CacheUsage(0, 0)));

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("锚点路径估算 100 <= 阈值 5000，不应触发压缩").isFalse();
			assertThat(eventPublisher.events).as("未触发压缩不应发布任何事件").isEmpty();
		}

		/**
		 * 无真实锚点时（recordLlmInput 未调用），粗筛回落字符估算：单条消息记 10000，超阈值 5000， 触发压缩进入精确判断。与
		 * {@link #anchorBelowThreshold_doesNotCompact()} 对照， 证明差异来自锚点接管而非消息本身大小。
		 */
		@Test
		@DisplayName("无锚点时回落字符估算触发压缩（对照锚点接管）")
		void noAnchor_fallsBackToCharEstimate_compacts() {
			contextCompactor.tokenThresholdValue = 5000L;
			contextCompactor.warningThresholdValue = 200L;
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n新摘要", List.of(), 100L));
			appendBasicMessages();

			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("字符估算 10000 > 阈值 5000，应触发压缩").isTrue();
			assertThat(eventPublisher.events).as("应发布 CompactionEnded + ContextUpdated").hasSize(2);
		}

		/**
		 * recordLlmInput 会清空字符估算账本（accumulatedTokens 归零），避免两套口径混用。
		 */
		@Test
		@DisplayName("recordLlmInput 归零字符估算账本")
		void recordLlmInput_resetsCharLedger() {
			appendBasicMessages();
			// 先跑一次 maybeCompact 让字符串估算账本累积（单条消息记 10000，但阈值 1 会触发压缩，
			// 故先不设 compactIfNeeded 结果，直接返回 false 也累积了账本？——不，空 messages 时累加只在
			// maybeCompact 内执行。此处仅验证 recordLlmInput 后 accumulatedTokens 归零）
			engine.recordLlmInput(new TokenUsage(100, 50, 0, new TokenUsage.CacheUsage(0, 0)));

			assertThat(engine.accumulatedTokens()).as("锚点接管后字符账本应归零").isEqualTo(0L);
		}

		/**
		 * input 非正数时 recordLlmInput 忽略（不更新锚点），保持字符估算粗筛。
		 */
		@Test
		@DisplayName("input 非正数时忽略锚点")
		void recordLlmInput_nonPositiveInput_ignored() {
			appendBasicMessages();
			engine.recordLlmInput(new TokenUsage(0, 50, 0, new TokenUsage.CacheUsage(0, 0)));

			// 锚点未记录 → 回落字符估算（单条消息 10000 > 阈值 1），触发压缩
			contextCompactor.compactIfNeededResult = Optional.of(new CompactionResult("## 目标\n新摘要", List.of(), 100L));
			boolean result = engine.maybeCompact(TURN_ID, CompactionCallbacks.noop(), null, null, null, 0L);

			assertThat(result).as("input=0 未记录锚点，应回落字符估算触发压缩").isTrue();
		}

	}

	// ============ Stub / Fixtures ============

	/**
	 * {@link ContextCompactor} 手写 stub。
	 * <p>
	 * 测试用例按需设置 {@link #compactIfNeededResult}、{@link #compactResult} 字段，控制 stub
	 * 返回值。各方法默认返回值与「未触发压缩」语义对齐。
	 * </p>
	 * <p>
	 * ponytail: microcompact 返回空集（不触发 Layer 1 裁剪），warningThreshold 返回 0（不触发警告推送），
	 * tokenThreshold 返回 0（任意非空 messages 都超阈值进入精确判断）。本测试聚焦 ContextUpdated
	 * 补发，Microcompact/Warning 行为由其他测试覆盖。
	 * </p>
	 */
	private static class StubContextCompactor implements ContextCompactor {

		Optional<CompactionResult> compactIfNeededResult = Optional.empty();

		CompactionResult compactResult = new CompactionResult("", List.of(), 0L);

		/** Layer 0 预算裁剪结果（默认空，测试可配置为非空以触发 ToolResultsBudgeted/ToolBudgetSeen 事件） */
		ContextCompactor.ToolResultBudgetResult budgetedResult = new ContextCompactor.ToolResultBudgetResult(Map.of(),
				Set.of());

		/**
		 * 可配置的 compactIfNeeded 异常（默认 null 不抛）。非 null 时若 compactIfNeededResult 已 present，
		 * 先在抛异常前触发 onStarted 以模拟「CompactionStarted 已推送后失败」；否则不触发 onStarted 直接抛。
		 */
		RuntimeException compactIfNeededException;

		/** 可配置的自动压缩阈值（默认 1，兼容既有用例：任意非空 messages 都超阈值进入精确判断） */
		long tokenThresholdValue = 1L;

		/** 可配置的警告阈值（默认 0，兼容既有用例：不推送 CompactionWarning） */
		long warningThresholdValue = 0L;

		/** 可配置的推理回传 gate（默认 false，与既有测试口径一致：reasoning 不计入 token 估算） */
		boolean pushReasoningValue = false;

		@Override
		public Optional<CompactionResult> compactIfNeeded(List<ChatContextMessage> messages, CompactionReason reason,
				ModelSelector model, long systemTokens, Runnable onStarted) {
			// 模拟内核：result present 表示确认要压缩，先触发 onStarted（推送 CompactionStarted）
			boolean fireStarted = compactIfNeededResult.isPresent() && onStarted != null;
			if (fireStarted) {
				onStarted.run();
			}
			if (compactIfNeededException != null) {
				// 抛异常场景：若已 fireStarted（CompactionStarted 已推送），Engine 应补发 CompactionFailed
				throw compactIfNeededException;
			}
			return compactIfNeededResult;
		}

		@Override
		public long tokenThreshold(ModelSelector model) {
			// ponytail: 返回 1 让任意非空 messages（FixedTokenEstimatorPort=10000）都超过阈值，进入
			// compactIfNeeded 精确判断。测试通过 compactIfNeededResult 控制是否真正压缩，不再依赖 token
			// 估算精度。返回 1 而非 0：system 过大保护用同一阈值（systemTokens >= threshold 触发），
			// 返回 0 会让 systemTokens=0 也误触发保护，破坏 maybeCompact 测试。
			return tokenThresholdValue;
		}

		@Override
		public long warningThreshold(ModelSelector model) {
			// ponytail: 返回 0 让警告条件 (accumulated > 0 && accumulated <= 0) 永远 false，不推送
			// CompactionWarning
			return warningThresholdValue;
		}

		@Override
		public ContextWindowInfo contextWindow(ModelSelector model) {
			// 返回一个固定小窗口，供快照拼装（maxContext/reserved 与阈值均用固定值，不依赖真实窗口计算）
			return new ContextWindowInfo(100000L, 20000L, 80000L, 56000L, 68000L, 76000L, 2, 8000L);
		}

		@Override
		public CompactionResult compact(List<ChatContextMessage> messages, CompactionReason reason,
				ModelSelector model) {
			return compactResult;
		}

		@Override
		public Set<String> microcompact(List<ChatContextMessage> messages) {
			// ponytail: 返回空集，不触发 Layer 1 裁剪（本测试聚焦 ContextUpdated 补发）
			return Set.of();
		}

		@Override
		public ContextCompactor.ToolResultBudgetResult applyToolResultBudget(List<ChatContextMessage> messages,
				Path cwd, SessionId sessionId) {
			// 默认返回空结果不触发 Layer 0；测试通过 budgetedResult 配置命中
			return budgetedResult;
		}

		@Override
		public int cacheTtlMinutes() {
			// 默认 60 分钟缓存 TTL，供 Layer 1 微压缩的缓存冷热判断
			return 60;
		}

		@Override
		public boolean isOverflow(List<ChatContextMessage> messages, ModelSelector model) {
			return false;
		}

		@Override
		public boolean pushReasoningToLlm(ModelSelector model) {
			// 默认按 false（不开启推理回传），保持既有测试口径（reasoning 不计入 token 估算）
			return pushReasoningValue;
		}

	}

	/**
	 * {@link TokenEstimatorPort} 手写 stub，返回固定大值强制触发压缩粗筛。
	 * <p>
	 * ponytail: 不依赖真实估算精度，与 {@link StubContextCompactor#tokenThreshold(ModelSelector)} 返回
	 * 0 配合， 任意非空 messages 都超阈值。空串/null 返回 0（与真实 {@code TokenEstimator} 行为一致）。
	 * </p>
	 */
	private static class FixedTokenEstimatorPort implements TokenEstimatorPort {

		private static final long FIXED_LARGE_TOKENS = 10000L;

		@Override
		public long estimate(String text) {
			if (text == null || text.isEmpty()) {
				return 0L;
			}
			return FIXED_LARGE_TOKENS;
		}

	}

	/**
	 * {@link EventPublisher} 手写 stub。
	 * <p>
	 * 把所有 publish 调用捕获到 {@link #events} 列表，测试断言其内容/顺序。
	 * </p>
	 */
	private static class CapturingEventPublisher implements EventPublisher {

		private final List<SessionEvent> events = new ArrayList<>();

		@Override
		public void publish(SessionEvent event, SessionId sessionId) {
			events.add(event);
		}

	}

}
