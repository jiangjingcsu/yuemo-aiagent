package com.yuemo.ai.chat.domain.model.session.usage;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.StepEnded;
import com.yuemo.ai.chat.domain.model.session.event.TurnEnded;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SessionUsage} 单元测试。
 * <p>
 * 覆盖 turn 级缓存重构后的两个核心能力：从持久化快照重建账本（{@link SessionUsage#reconstitute}，turn 开始时
 * 恢复基线）与事件驱动累加（{@link SessionUsage#applyEvents}，turn 进行中实时记账）。 不启动 Spring 容器，纯领域模型测试。
 * </p>
 */
@DisplayName("SessionUsage 用量账本")
class SessionUsageTest {

	private static final SessionId SID = SessionId.of("ses_test");

	private static final TurnId TURN = TurnId.of("turn_1");

	private static final StepId STEP = StepId.of("step_1");

	private static final Instant T1 = Instant.parse("2026-08-01T00:00:00Z");

	private static final UsageTotals TOTALS = new UsageTotals(100L, 200L, 50L, 10L, 5L,
			new Cost(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.valueOf(11)));

	/** 构造带 seq 的 EventEnvelope */
	private static EventEnvelope envelope(com.yuemo.ai.chat.domain.model.session.event.SessionEvent event, long seq) {
		return new EventEnvelope(EventId.of("evt_" + seq), "test", event, seq, null);
	}

	@Nested
	@DisplayName("snapshot 快照重建")
	class ReconstituteTest {

		@Test
		@DisplayName("从完整快照恢复 session 级累计")
		void shouldRestoreSessionTotals() {
			UsageSnapshot snapshot = new UsageSnapshot(SID, TOTALS, Map.of());

			SessionUsage usage = SessionUsage.reconstitute(snapshot);

			assertThat(usage.sessionId()).isEqualTo(SID);
			assertThat(usage.sessionTotals()).usingRecursiveComparison().isEqualTo(TOTALS);
		}

		@Test
		@DisplayName("从快照恢复 turn+step 三层账本及完成时间")
		void shouldRestoreTurnAndStepHierarchy() {
			UsageSnapshot.StepUsageSnapshot stepSnap = new UsageSnapshot.StepUsageSnapshot(STEP, TOTALS);
			UsageSnapshot.TurnUsageSnapshot turnSnap = new UsageSnapshot.TurnUsageSnapshot(TURN, TOTALS, T1,
					Map.of(STEP, stepSnap));
			UsageSnapshot snapshot = new UsageSnapshot(SID, TOTALS, Map.of(TURN, turnSnap));

			SessionUsage usage = SessionUsage.reconstitute(snapshot);

			// turn 维度：总量 + 完成时间恢复
			assertThat(usage.liveTurnTotals(TURN)).usingRecursiveComparison().isEqualTo(TOTALS);
			// 快照回读等价（round-trip）
			UsageSnapshot roundTrip = usage.snapshot();
			assertThat(roundTrip.turns()).containsKey(TURN);
			assertThat(roundTrip.turns().get(TURN).steps()).containsKey(STEP);
			assertThat(roundTrip.turns().get(TURN).steps().get(STEP).ownUsage()).usingRecursiveComparison()
				.isEqualTo(TOTALS);
		}

		@Test
		@DisplayName("空快照（全零基线）重建为空账本")
		void shouldReconstituteFromEmptySnapshot() {
			SessionUsage usage = SessionUsage.reconstitute(new UsageSnapshot(SID, UsageTotals.zero(), Map.of()));

			assertThat(usage.sessionTotals().isZero()).isTrue();
			assertThat(usage.liveTurnTotals(TURN).isZero()).isTrue();
		}

	}

	@Nested
	@DisplayName("applyEvents 事件累加")
	class ApplyEventsTest {

		private SessionUsage newUsage() {
			return SessionUsage.create(SID);
		}

		@Test
		@DisplayName("StepEnded 累加到 turn 与 session 累计")
		void shouldAccumulateOnStepEnded() {
			SessionUsage usage = newUsage();
			StepEnded stepEnded = new StepEnded(SID, TURN, STEP, FinishReason.STOP,
					new Cost(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.valueOf(11)),
					new TokenUsage(100L, 200L, 50L, new TokenUsage.CacheUsage(10L, 5L)), List.of(), T1);

			usage.applyEvents(List.of(envelope(stepEnded, 1)));

			assertThat(usage.liveTurnTotals(TURN)).usingRecursiveComparison().isEqualTo(TOTALS);
			assertThat(usage.sessionTotals()).usingRecursiveComparison().isEqualTo(TOTALS);
		}

		@Test
		@DisplayName("同一 turn 多 step 累加为总和")
		void shouldAccumulateAcrossSteps() {
			SessionUsage usage = newUsage();
			StepEnded s1 = new StepEnded(SID, TURN, STEP, FinishReason.TOOL_CALLS,
					new Cost(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.valueOf(11)),
					new TokenUsage(100L, 200L, 50L, new TokenUsage.CacheUsage(10L, 5L)), List.of(), T1);
			StepEnded s2 = new StepEnded(SID, TURN, StepId.of("step_2"), FinishReason.STOP,
					new Cost(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.valueOf(11)),
					new TokenUsage(100L, 200L, 50L, new TokenUsage.CacheUsage(10L, 5L)), List.of(), T1);

			usage.applyEvents(List.of(envelope(s1, 1), envelope(s2, 2)));

			UsageTotals expected = TOTALS.add(TOTALS);
			assertThat(usage.liveTurnTotals(TURN)).usingRecursiveComparison().isEqualTo(expected);
			assertThat(usage.sessionTotals()).usingRecursiveComparison().isEqualTo(expected);
		}

		@Test
		@DisplayName("TurnEnded 标记 turn 完成，快照含 finishedAt")
		void shouldFinalizeTurnOnTurnEnded() {
			SessionUsage usage = newUsage();
			usage
				.applyEvents(List.of(
						envelope(new StepEnded(SID, TURN, STEP, FinishReason.STOP, null,
								new TokenUsage(100L, 200L, 50L, new TokenUsage.CacheUsage(0L, 0L)), List.of(), T1), 1),
						envelope(new TurnEnded(SID, TURN, T1, null), 2)));

			UsageSnapshot.TurnUsageSnapshot turnSnap = usage.snapshot().turns().get(TURN);
			assertThat(turnSnap).isNotNull();
			assertThat(turnSnap.finishedAt()).isEqualTo(T1);
		}

		@Test
		@DisplayName("空事件列表不报错")
		void shouldIgnoreEmptyEvents() {
			SessionUsage usage = newUsage();
			usage.applyEvents(List.of());
			assertThat(usage.sessionTotals().isZero()).isTrue();
		}

	}

	@Nested
	@DisplayName("基线叠加")
	class BaselineAccumulationTest {

		@Test
		@DisplayName("reconstitute 恢复基线后，新 turn 的 StepEnded 在基线上累加")
		void shouldAccumulateOnTopOfReconstitutedBaseline() {
			// 上一 turn 已持久化基线
			UsageSnapshot baseline = new UsageSnapshot(SID, TOTALS, Map.of());
			SessionUsage usage = SessionUsage.reconstitute(baseline);

			// 新 turn 累加等价用量
			usage
				.applyEvents(List.of(envelope(
						new StepEnded(SID, TurnId.of("turn_2"), STEP, FinishReason.STOP,
								new Cost(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.valueOf(11)),
								new TokenUsage(100L, 200L, 50L, new TokenUsage.CacheUsage(10L, 5L)), List.of(), T1),
						10)));

			// session 累计 = 基线 + 新 turn
			assertThat(usage.sessionTotals()).usingRecursiveComparison().isEqualTo(TOTALS.add(TOTALS));
		}

	}

}