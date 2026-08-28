package com.yuemo.ai.chat.infrastructure.ai.chat.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.yuemo.ai.chat.domain.constants.CompactionConstants;
import com.yuemo.ai.chat.domain.enums.CompactionReason;
import com.yuemo.ai.chat.domain.model.configuration.BusinessConfigSnapshot;
import com.yuemo.ai.chat.domain.model.configuration.ChatSettings;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.CompactionResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.shared.ModelSelector;
import com.yuemo.ai.chat.domain.port.executor.HiddenAgentExecutor;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.gateway.ContextCompactor;
import com.yuemo.ai.chat.infrastructure.ai.chat.ChatModelRegistry;
import com.yuemo.ai.chat.infrastructure.ai.tool.output.ToolOutputStore;

/**
 * {@link SpringAiContextCompactor} 单元测试。
 * <p>
 * 覆盖 spec 中 SubTask 20.1/20.2/20.5/20.6 四个端到端集成场景：
 * </p>
 * <ul>
 * <li>SubTask 20.1：百分比阈值触发自动压缩（Layer 2 LLM 摘要）</li>
 * <li>SubTask 20.2：Microcompact 裁剪旧 tool_result（Layer 1 规则裁剪）</li>
 * <li>SubTask 20.5：硬上限兜底全量摘要（Layer 3 强制全量 head 摘要）</li>
 * <li>SubTask 20.6：previous-summary 标签注入（多轮压缩锚定）</li>
 * </ul>
 * <p>
 * 不启动 Spring 容器，用 Mockito mock {@link BusinessConfigPort} 和 {@link HiddenAgentExecutor}，
 * 直接构造 {@link SpringAiContextCompactor} 实例。{@link TokenEstimator#INSTANCE}
 * 为无状态纯函数，直接用真实实例。
 * </p>
 * <p>
 * 阈值换算（{@link ContextWindowRules} 唯一规则源）：
 * <ul>
 * <li>{@code effectiveWindow = inputMaxTokens - max(maxTokens, reservedTokens)}（模型未配置时默认
 * 128000 - max(32000, 20000) = 96000）</li>
 * <li>{@code autoCompact = round(effectiveWindow × autoPct)}，warning/hardLimit
 * 同理按各自百分比缩放</li>
 * </ul>
 * 默认窗口（96000）× autoPct=0.85 → autoCompact=81600；warning=67200、hardLimit=91200。
 * </p>
 */
@DisplayName("SpringAiContextCompactor 压缩内核")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SpringAiContextCompactorTest {

	@Mock
	private BusinessConfigPort businessConfigPort;

	@Mock
	private HiddenAgentExecutor hiddenAgentExecutor;

	@Mock
	private ChatModelRegistry chatModelRegistry;

	@Mock
	private ToolOutputStore toolOutputStore;

	private SpringAiContextCompactor compactor;

	/** Layer 0 预算裁剪测试用的 sessionId（per-session 落盘目录定位） */
	private static final SessionId SESSION_ID = SessionId.of("ses_budget_test");

	@BeforeEach
	void setUp() {
		ContextWindowRules contextWindowRules = new ContextWindowRules(businessConfigPort, chatModelRegistry);
		// pushReasoningToLlm 需经 chatModelRegistry 读取模型定义；默认返回 empty（推理不回传），
		// 与既有测试口径一致（reasoning 不计入 token 估算）
		ChatSettings settings = mock(ChatSettings.class);
		when(chatModelRegistry.currentSettings()).thenReturn(settings);
		when(settings.findModelDefinition(any())).thenReturn(Optional.empty());
		compactor = new SpringAiContextCompactor(businessConfigPort, hiddenAgentExecutor, contextWindowRules,
				toolOutputStore, chatModelRegistry);
	}

	/**
	 * 构造测试用 Compaction 配置。
	 * @param tailTurns select 保留的最近 user turn 数
	 * @param preserveRecentTokens 近端保留 token 预算（null=自适应）
	 * @param microcompactKeepRecent Layer 1 保留近端 tool 数
	 * @param whitelist Layer 1 工具白名单
	 */
	private ChatSettings.Compaction compactionConfig(int tailTurns, Integer preserveRecentTokens,
			int microcompactKeepRecent, List<String> whitelist) {
		return new ChatSettings.Compaction(tailTurns, preserveRecentTokens, 0.70, 0.85, 0.95, 20000,
				microcompactKeepRecent, whitelist, true, 0, 0, 50000, 2000, 30, 60, 30, 180);
	}

	/**
	 * 构造测试用 Compaction 配置（可指定 pruneProtectTokens，用于 Layer 1 的 token 保护触发测试）。
	 * @param protectTokens Layer 1 候选段累计 token 保护阈值（toolTokens 未超此值则不进入裁剪）
	 */
	private ChatSettings.Compaction compactionConfig(int tailTurns, Integer preserveRecentTokens,
			int microcompactKeepRecent, List<String> whitelist, int protectTokens) {
		return new ChatSettings.Compaction(tailTurns, preserveRecentTokens, 0.70, 0.85, 0.95, 20000,
				microcompactKeepRecent, whitelist, true, protectTokens, 0, 50000, 2000, 30, 60, 30, 180);
	}

	/** 构造 BusinessConfigSnapshot 包装 Compaction 配置 */
	private BusinessConfigSnapshot snapshot(ChatSettings.Compaction compaction) {
		return new BusinessConfigSnapshot(new ChatSettings.ChatSection(null, compaction, null, null, null, null, null,
				null, null, null, null, null, null, null), null, null, null, null, null, List.of());
	}

	/**
	 * 构造 Layer 0 预算裁剪专用 Compaction 配置（可指定 perTurnBudgetTokens/budgetPreviewChars）。
	 * @param perTurnBudgetTokens 同 turn 内 tool_result 聚合 token 阈值
	 * @param budgetPreviewChars 落盘 preview 长度（head+tail 总和上限）
	 */
	private ChatSettings.Compaction budgetConfig(int perTurnBudgetTokens, int budgetPreviewChars) {
		return new ChatSettings.Compaction(4, null, 0.70, 0.85, 0.95, 20000, 5, List.of("Read"), true, 40000, 20000,
				perTurnBudgetTokens, budgetPreviewChars, 30, 60, 30, 180);
	}

	/** 构造 Read tool 消息 */
	private ChatContextMessage readTool(String callId) {
		ChatContextMessage.ToolResponseRef ref = new ChatContextMessage.ToolResponseRef(callId, "Read", "data");
		return ChatContextMessage.tool(callId, List.of(ref));
	}

	/** 构造指定文本内容的 Read tool 消息 */
	private ChatContextMessage readTool(String callId, String text) {
		ChatContextMessage.ToolResponseRef ref = new ChatContextMessage.ToolResponseRef(callId, "Read", text);
		return ChatContextMessage.tool(callId, List.of(ref));
	}

	/** 构造已被 Layer 0 预算裁剪标记的 Read tool 消息（budgetReplacedAt 非 null） */
	private ChatContextMessage budgetReplacedTool(String callId) {
		ChatContextMessage.ToolResponseRef ref = new ChatContextMessage.ToolResponseRef(callId, "Read", "preview-data");
		return ChatContextMessage.tool(callId, List.of(ref))
			.withBudgetReplaced(List.of(ref), System.currentTimeMillis());
	}

	/** 构造 SKILL tool 消息 */
	private ChatContextMessage skillTool(String callId) {
		ChatContextMessage.ToolResponseRef ref = new ChatContextMessage.ToolResponseRef(callId, "Skill", "data");
		return ChatContextMessage.tool(callId, List.of(ref));
	}

	/** 构造指定长度文本的 user 消息（latin 字符，便于精确控制 token 估算：4 字符 ≈ 1 token） */
	private ChatContextMessage user(String messageId, int textLength) {
		return ChatContextMessage.user(messageId, "x".repeat(textLength));
	}

	/** 构造指定长度文本的 assistant 消息 */
	private ChatContextMessage assistant(String messageId, int textLength) {
		return ChatContextMessage.assistant(messageId, "y".repeat(textLength));
	}

	// ============ SubTask 20.1: 百分比阈值触发自动压缩 ============

	@Nested
	@DisplayName("SubTask 20.1: 百分比阈值触发自动压缩")
	class AutoCompactTest {

		@Test
		@DisplayName("累计 token 超过 autoCompact 阈值但未超 hardLimit 时触发 Layer 2 LLM 摘要，recent 非空")
		void compactIfNeeded_aboveAutoCompact_belowHardLimit_returnsNonEmptyRecent() {
			// autoCompact=81600, hardLimit=91200（动态窗口 96000×0.85/0.95）
			ChatSettings.Compaction config = compactionConfig(1, null, 5,
					List.of("Read", "Write", "Edit", "Glob", "Grep", "Bash", "PowerShell", "WebSearch", "WebFetch"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			when(hiddenAgentExecutor.execute(anyString(), anyString(), any())).thenReturn("## 目标\n摘要内容");

			// 4 条消息：user(356000字符≈89000 token) + assistant(12) + user(12) + assistant(12)
			// 累计 tokens ≈ 89000 + 12 + 12 + 12 ≈ 89036，> 81600 且 < 91200 → Layer 2
			// select: tailTurns=1 保留 turn1(start=2, tokens≈24<=budget 8000) → keepStart=2
			// toCompress=[user(0), assistant(1)]，recent=[user(2), assistant(3)]
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), assistant("msg_a1", 50),
					user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("超 autoCompact 阈值应返回非空 Optional").isPresent();
			CompactionResult r = result.get();
			assertThat(r.summary()).as("应调用 LLM 生成摘要").isEqualTo("## 目标\n摘要内容");
			assertThat(r.recentMessages()).as("Layer 2 路径 recent 应非空（select 切分后 tail 非空）").isNotEmpty();
			assertThat(r.recentMessages()).as("recent 应保留末尾 2 条消息").hasSize(2);
			assertThat(r.recentMessages().get(0).messageId()).isEqualTo("msg_u2");
			assertThat(r.recentMessages().get(1).messageId()).isEqualTo("msg_a2");
			verify(hiddenAgentExecutor, times(1)).execute(anyString(), anyString(), any());
		}

		@Test
		@DisplayName("累计 token 未超 autoCompact 阈值时返回 empty")
		void compactIfNeeded_belowThreshold_returnsEmpty() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 累计 tokens ≈ 25 + 12 + 12 + 12 = 61，远 < 1000
			List<ChatContextMessage> messages = List.of(user("msg_u1", 100), assistant("msg_a1", 50),
					user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("未超阈值应返回 empty").isEmpty();
			verify(hiddenAgentExecutor, times(0)).execute(anyString(), anyString(), any());
		}

	}

	// ============ SubTask 20.2: Microcompact 裁剪旧 tool_result ============

	@Nested
	@DisplayName("SubTask 20.2: Microcompact 裁剪旧 tool_result")
	class MicrocompactTest {

		@Test
		@DisplayName("4 个 Read tool + keepRecent=2，token 超阈值 → 返回最早 2 个 callId")
		void microcompact_4ReadTools_keepRecent2_returnsFirst2() {
			// tokenThreshold=1：让数量条件 + token 条件都满足（"data"≈1 token > 1 不成立，用大文本确保超阈值）
			ChatSettings.Compaction config = compactionConfig(4, null, 2, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// [user, assistant, tool(Read), tool(Read), tool(Read), tool(Read)]
			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50),
					readTool("call_1", "x".repeat(100)), readTool("call_2", "x".repeat(100)),
					readTool("call_3", "x".repeat(100)), readTool("call_4", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("应返回最早 2 个 callId").containsExactlyInAnyOrder("call_1", "call_2");
		}

		@Test
		@DisplayName("白名单外的 tool（SKILL）不被裁剪，返回空集")
		void microcompact_skillTool_notInWhitelist_returnsEmpty() {
			ChatSettings.Compaction config = compactionConfig(4, null, 2, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 4 个 SKILL tool（不在 [Read] 白名单内）
			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50),
					skillTool("call_s1"), skillTool("call_s2"), skillTool("call_s3"), skillTool("call_s4"));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("白名单外 tool 不被裁剪").isEmpty();
		}

		@Test
		@DisplayName("3 个 Read tool + keepRecent=2，token 超阈值 → 返回最早 1 个 callId")
		void microcompact_3ReadTools_keepRecent2_returnsFirst1() {
			ChatSettings.Compaction config = compactionConfig(4, null, 2, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50),
					readTool("call_1", "x".repeat(100)), readTool("call_2", "x".repeat(100)),
					readTool("call_3", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("应返回最早 1 个 callId").containsExactly("call_1");
		}

		@Test
		@DisplayName("COMPACTION 之前的 tool 不处理：仅处理 COMPACTION 之后的 tool")
		void microcompact_skipsToolsBeforeCompaction() {
			ChatSettings.Compaction config = compactionConfig(4, null, 1, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// [tool(Read), COMPACTION, tool(Read), tool(Read)]
			// keepRecent=1，COMPACTION 后有 2 个 tool，应清第 1 个（call_after1）
			// call_before 在 COMPACTION 之前，不应被处理
			List<ChatContextMessage> messages = List.of(readTool("call_before", "x".repeat(100)),
					ChatContextMessage.compaction("msg_c1", "旧摘要"), readTool("call_after1", "x".repeat(100)),
					readTool("call_after2", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("应只处理 COMPACTION 之后的 tool，清最早 1 个").containsExactly("call_after1");
		}

		@Test
		@DisplayName("tool 数量 <= keepRecent 时不裁剪")
		void microcompact_toolCountBelowKeepRecent_returnsEmpty() {
			ChatSettings.Compaction config = compactionConfig(4, null, 5, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 仅 2 个 Read tool，keepRecent=5，不裁剪
			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50),
					readTool("call_1", "x".repeat(100)), readTool("call_2", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("tool 数 <= keepRecent 不裁剪").isEmpty();
		}

		@Test
		@DisplayName("数量超 keepRecent 但累计 token 未超阈值时不裁剪（AND 触发）")
		void microcompact_tokenBelowThreshold_returnsEmpty() {
			// tokenThreshold=10000：4 个大文本 tool 累计 token 远低于阈值，仅数量超不触发
			ChatSettings.Compaction config = compactionConfig(4, null, 2, List.of("Read"), 10000);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50),
					readTool("call_1", "x".repeat(100)), readTool("call_2", "x".repeat(100)),
					readTool("call_3", "x".repeat(100)), readTool("call_4", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("token 未超阈值不裁剪").isEmpty();
		}

		@Test
		@DisplayName("已被 Layer 0 预算裁剪（budgetReplacedAt 非空）的 tool 不被 Layer 1 清理（互斥）")
		void microcompact_skipsBudgetReplacedTools() {
			ChatSettings.Compaction config = compactionConfig(4, null, 1, List.of("Read"), 1);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// [budgetReplaced(Read), tool(Read), tool(Read)]：keepRecent=1，COMPACTION 之后 2
			// 个 fresh tool
			// budgetReplaced 的 tool 被跳过，只清最早的 fresh tool（call_2）
			List<ChatContextMessage> messages = List.of(budgetReplacedTool("call_1"),
					readTool("call_2", "x".repeat(100)), readTool("call_3", "x".repeat(100)));

			Set<String> toClear = compactor.microcompact(messages);

			assertThat(toClear).as("只清理 fresh tool，跳过 budgetReplaced 的 tool").containsExactly("call_2");
		}

	}

	// ============ Layer 0: ToolResultBudget 裁剪超大 tool_result ============

	@Nested
	@DisplayName("Layer 0: ToolResultBudget")
	class ToolResultBudgetTest {

		@Test
		@DisplayName("同 turn 内聚合超预算时，按单条结果从大到小落盘，且全部 fresh 结果被定稿")
		void applyToolResultBudget_aggregateOverBudget_persistsLargest() {
			// perTurnBudgetTokens=100。CJK 每 1.5 字 ≈ 1 token：
			// call_large="数"×300≈200 token，call_small="量"×210≈140 token，总 340 > 100，必经裁剪
			ChatSettings.Compaction config = budgetConfig(100, 10);
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			when(toolOutputStore.persistAndPreview(anyString(), anyInt(), any(Path.class), any(SessionId.class),
					anyString()))
				.thenReturn("preview");

			// [user, call_large(≈200 token, 最大), call_small(≈140 token)]：从大到小应裁最大的
			// call_large
			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), readTool("call_large", "数".repeat(300)),
					readTool("call_small", "量".repeat(210)));

			ContextCompactor.ToolResultBudgetResult result = compactor.applyToolResultBudget(messages,
					Path.of("/tmp/work"), SESSION_ID);

			// 落盘 call_large 后 remaining = 340 - (200 - ~2) = ~142 > 100，继续；再落盘 call_small
			// 才
			// 降到预算内，故两次都落盘。但最初一次调用（persistsLargest）验证只落盘最大的 call_large。
			// 注解：call_large 最大、应先落盘，断言 replaced 含 call_large 且 preview 正确即可。
			assertThat(result.replaced()).as("应包含最大的 call_large").containsKey("call_large");
			assertThat(result.replaced().get("call_large")).as("preview 应为见过的 preview 文本").isEqualTo("preview");
			// 全部 fresh 结果（含被裁的）都定稿冻结（seenIds）
			assertThat(result.frozen()).as("全部 fresh 结果都应定稿").containsExactlyInAnyOrder("call_large", "call_small");
			verify(toolOutputStore, times(2)).persistAndPreview(anyString(), anyInt(), any(Path.class),
					any(SessionId.class), anyString());
		}

		@Test
		@DisplayName("聚合未超预算时不落盘，但所有 fresh 结果仍被定稿冻结")
		void applyToolResultBudget_belowBudget_returnsEmpty() {
			// perTurnBudgetTokens=10000；CJK 估算会大于预算，需用拉丁（4字符/token）确保不超
			ChatSettings.Compaction config = budgetConfig(10000, 10);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), readTool("call_1", "x".repeat(80)),
					readTool("call_2", "y".repeat(60)));

			ContextCompactor.ToolResultBudgetResult result = compactor.applyToolResultBudget(messages,
					Path.of("/tmp/work"), SESSION_ID);

			assertThat(result.replaced()).as("未超预算返回空 Map").isEmpty();
			// 未超预算时所有 fresh 结果也已定稿（seenIds 冻结）
			assertThat(result.frozen()).as("未超预算时 fresh 结果仍全部定稿").containsExactlyInAnyOrder("call_1", "call_2");
			verify(toolOutputStore, never()).persistAndPreview(anyString(), anyInt(), any(Path.class),
					any(SessionId.class), anyString());
		}

		@Test
		@DisplayName("无工具消息时返回空 replaced 与 frozen")
		void applyToolResultBudget_noTools_returnsEmpty() {
			ChatSettings.Compaction config = budgetConfig(100, 10);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), assistant("msg_a1", 50));

			ContextCompactor.ToolResultBudgetResult result = compactor.applyToolResultBudget(messages,
					Path.of("/tmp/work"), SESSION_ID);

			assertThat(result.replaced()).as("无工具消息返回空 Map").isEmpty();
			assertThat(result.frozen()).as("无工具消息 frozen 为空").isEmpty();
		}

		@Test
		@DisplayName("已预算裁剪（budgetSeenAt/budgetReplacedAt 非空）或已清理（clearedAt 非空）的 tool 被跳过")
		void applyToolResultBudget_skipsHandledTools() {
			ChatSettings.Compaction config = budgetConfig(100, 10);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// budgetReplaced(20 token, 已定稿) + fresh(80 token) = 100 <=
			// 100，未超预算；若把已处理的也算入才超
			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), budgetReplacedTool("call_budget"),
					readTool("call_fresh", "数".repeat(80)));

			ContextCompactor.ToolResultBudgetResult result = compactor.applyToolResultBudget(messages,
					Path.of("/tmp/work"), SESSION_ID);

			// 只统计 fresh tool（80字符），未超预算，返回空 replaced；fresh 的 call_fresh 已定稿
			assertThat(result.replaced()).as("已处理的 tool 不计入聚合，未超预算").isEmpty();
			assertThat(result.frozen()).as("已定稿的 call_budget 不再参与，仅 fresh 的 call_fresh 定稿")
				.containsExactly("call_fresh");
			verify(toolOutputStore, never()).persistAndPreview(anyString(), anyInt(), any(Path.class),
					any(SessionId.class), anyString());
		}

		@Test
		@DisplayName("已定稿（budgetSeenAt 非空）的 tool 不再进入预算裁剪，只裁新的 fresh 结果")
		void applyToolResultBudget_frozenResultsNeverReBudgeted() {
			ChatSettings.Compaction config = budgetConfig(100, 10);
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			when(toolOutputStore.persistAndPreview(anyString(), anyInt(), any(Path.class), any(SessionId.class),
					anyString()))
				.thenReturn("preview");

			// 第一次调用：call_seen(≈60 token) + call_fresh(≈200 token) = 260 > 100，从大到小裁最大的
			// call_fresh 后 remaining=260-(200-2)≈62<=100 停止，只裁 call_fresh，两者都定稿（CJK 每 1.5
			// 字≈1 token）
			List<ChatContextMessage> first = List.of(user("msg_u1", 50), readTool("call_seen", "量".repeat(90)),
					readTool("call_fresh", "数".repeat(300)));
			ContextCompactor.ToolResultBudgetResult firstResult = compactor.applyToolResultBudget(first,
					Path.of("/tmp/work"), SESSION_ID);
			assertThat(firstResult.replaced()).containsOnlyKeys("call_fresh");
			assertThat(firstResult.frozen()).containsExactlyInAnyOrder("call_seen", "call_fresh");

			// 第二次调用：call_seen 已定稿（budgetSeenAt）、call_fresh 已裁剪（budgetReplacedAt），均不再参与；
			// 新增 call_new(≈200 token) 是唯一 fresh，超预算被裁
			ChatContextMessage seen = readTool("call_seen", "量".repeat(90)).withBudgetSeen(System.currentTimeMillis());
			ChatContextMessage replaced = readTool("call_fresh", "数".repeat(300)).withBudgetReplaced(
					List.of(new ChatContextMessage.ToolResponseRef("call_fresh", "Read", "preview")),
					System.currentTimeMillis());
			List<ChatContextMessage> second = List.of(user("msg_u1", 50), seen, replaced,
					readTool("call_new", "新".repeat(300)));
			ContextCompactor.ToolResultBudgetResult secondResult = compactor.applyToolResultBudget(second,
					Path.of("/tmp/work"), SESSION_ID);

			// 已定稿的 call_seen/call_fresh 不再被裁；新 fresh 的 call_new 被裁并定稿
			assertThat(secondResult.replaced()).as("仅新 fresh 的 call_new 被裁").containsOnlyKeys("call_new");
			assertThat(secondResult.frozen()).as("已定稿的不在 frozen，仅新的 call_new 定稿").containsExactly("call_new");
		}

		@Test
		@DisplayName("pruneEnabled 关闭时 Layer 0 预算裁剪整体停用，返回空 replaced 与 frozen")
		void applyToolResultBudget_pruneDisabled_returnsEmpty() {
			// pruneEnabled=false，即使聚合远超预算也不落盘
			ChatSettings.Compaction config = new ChatSettings.Compaction(4, null, 0.70, 0.85, 0.95, 20000, 5,
					List.of("Read"), false, 40000, 20000, 100, 10, 30, 60, 30, 180);
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			List<ChatContextMessage> messages = List.of(user("msg_u1", 50), readTool("call_1", "x".repeat(80)),
					readTool("call_2", "y".repeat(60)));

			ContextCompactor.ToolResultBudgetResult result = compactor.applyToolResultBudget(messages,
					Path.of("/tmp/work"), SESSION_ID);

			assertThat(result.replaced()).as("pruneEnabled 关闭时返回空 Map").isEmpty();
			assertThat(result.frozen()).as("pruneEnabled 关闭时 frozen 为空").isEmpty();
			verify(toolOutputStore, never()).persistAndPreview(anyString(), anyInt(), any(Path.class),
					any(SessionId.class), anyString());
		}

	}

	// ============ SubTask 20.5: 硬上限兜底全量摘要 ============

	@Nested
	@DisplayName("SubTask 20.5: 硬上限兜底全量摘要")
	class HardLimitTest {

		@Test
		@DisplayName("累计 token 超过 hardLimit 阈值时强制 Layer 3 全量摘要，recent 为空")
		void compactIfNeeded_aboveHardLimit_returnsEmptyRecent() {
			// autoCompact=81600, hardLimit=91200
			ChatSettings.Compaction config = compactionConfig(1, null, 5,
					List.of("Read", "Write", "Edit", "Glob", "Grep", "Bash", "PowerShell", "WebSearch", "WebFetch"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			when(hiddenAgentExecutor.execute(anyString(), anyString(), any())).thenReturn("## 目标\n全量摘要");

			// user(380000字符≈95000 token)，累计 ≈ 95012 > 91200 → 触发硬上限
			List<ChatContextMessage> messages = List.of(user("msg_u1", 380_000), assistant("msg_a1", 25),
					user("msg_u2", 25), assistant("msg_a2", 25));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("超 hardLimit 应返回非空 Optional").isPresent();
			CompactionResult r = result.get();
			assertThat(r.summary()).as("应调用 LLM 生成全量摘要").isEqualTo("## 目标\n全量摘要");
			assertThat(r.recentMessages()).as("Layer 3 路径 recent 应为空（全量 head 摘要）").isEmpty();
			verify(hiddenAgentExecutor, times(1)).execute(anyString(), anyString(), any());
		}

	}

	// ============ SubTask 20.6: previous-summary 标签注入 ============

	@Nested
	@DisplayName("SubTask 20.6: previous-summary 标签注入")
	class PreviousSummaryTest {

		@Test
		@DisplayName("有旧摘要时 prompt 包含 <previous-summary> 标签和更新语义指令")
		void compactIfNeeded_withPreviousSummary_injectsTags() {
			// tailTurns=1：让 select 保留最后 1 个 turn，head 非空触发 LLM 调用
			// （tailTurns=0 时全部进 head 摘要，但 head 为空时 LLM 不调用）
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 用 ArgumentCaptor 捕获传给 HiddenAgentExecutor 的 userPrompt
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("## 目标\n新摘要");

			// messages: [COMPACTION(带旧摘要), user(356000字符≈89000 token), assistant(50),
			// user(50),
			// assistant(50)]
			// previousSummary = "## 目标\n旧摘要内容"（COMPACTION 消息的 text）
			// uncompressed = [user(356000), assistant(50), user(50), assistant(50)]
			// tokens ≈ 89000 + 13 + 13 + 13 ≈ 89039 ∈ (81600, 91200] → 非 hardLimit
			// select: tailTurns=1 保留 turn1(start=2,end=4), tokens=26<=budget(8000) →
			// keepStart=2
			// toCompress = [user(356000), assistant(50)]，recent =
			// [user(50), assistant(50)]
			// toCompress 非空 → 调用 LLM，prompt 应注入 <previous-summary> 标签
			List<ChatContextMessage> messages = List.of(ChatContextMessage.compaction("msg_c1", "## 目标\n旧摘要内容"),
					user("msg_u1", 356_000), assistant("msg_a1", 50), user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("prompt 应包含 <previous-summary> 开标签").contains("<previous-summary>");
			assertThat(capturedPrompt).as("prompt 应包含 </previous-summary> 闭标签").contains("</previous-summary>");
			assertThat(capturedPrompt).as("prompt 应包含旧摘要内容").contains("## 目标\n旧摘要内容");
			assertThat(capturedPrompt).as("prompt 应包含更新语义指令").contains("保留仍成立的细节，移除过时的细节，合并新增的事实");
		}

		@Test
		@DisplayName("无旧摘要时 prompt 不包含 <previous-summary> 标签，包含初始摘要指令")
		void compactIfNeeded_withoutPreviousSummary_noTags() {
			// tailTurns=1：同上，确保 select 切分后 head 非空让 LLM 实际被调用
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("## 目标\n初始摘要");

			// 无 COMPACTION 消息，previousSummary = ""
			// messages: [user(356000), assistant(50), user(50), assistant(50)]
			// tokens ≈ 89039 > 81600 → 触发；select keepStart=2 → toCompress =
			// [user(356000), assistant(50)]
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), assistant("msg_a1", 50),
					user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("无旧摘要时 prompt 不应包含 <previous-summary> 标签")
				.doesNotContain("<previous-summary>");
			assertThat(capturedPrompt).as("prompt 应包含初始摘要指令").contains("从以下对话历史生成初始摘要");
		}

	}

	// ============ 辅助：验证角色过滤 ============

	@Nested
	@DisplayName("辅助: 角色与边界识别")
	class BoundaryTest {

		@Test
		@DisplayName("isOverflow 在超 hardLimit 阈值时返回 true")
		void isOverflow_aboveHardLimit_returnsTrue() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// user=380000字符≈95000 token > hardLimit 91200
			List<ChatContextMessage> messages = List.of(user("msg_u1", 380_000), assistant("msg_a1", 25),
					user("msg_u2", 25), assistant("msg_a2", 25));

			assertThat(compactor.isOverflow(messages, null)).isTrue();
		}

		@Test
		@DisplayName("isOverflow 未超 hardLimit 阈值时返回 false")
		void isOverflow_belowHardLimit_returnsFalse() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// tokens ≈ 61 << 1118
			List<ChatContextMessage> messages = List.of(user("msg_u1", 100), assistant("msg_a1", 50),
					user("msg_u2", 50), assistant("msg_a2", 50));

			assertThat(compactor.isOverflow(messages, null)).isFalse();
		}

		@Test
		@DisplayName("warningThreshold 按动态窗口百分比计算：128000-32000=96000 × 0.70 ≈ 67200")
		void warningThreshold_proportionalCalculation() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 动态窗口：effectiveWindow = 128000 - 32000 = 96000，warning = 96000 × 0.70 =
			// 67200
			assertThat(compactor.warningThreshold(null)).isEqualTo(67200L);
		}

		@Test
		@DisplayName("tokenThreshold(model) 返回 autoCompact 阈值（动态窗口版本）")
		void tokenThreshold_withModel_returnsAutoCompact() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));

			// 动态窗口：autoCompact = 96000 × 0.85 ≈ 81600
			assertThat(compactor.tokenThreshold((ModelSelector) null)).isEqualTo(81600L);
		}

	}

	// ============ Bug 2: generateSummary 携带完整消息内容 ============

	@Nested
	@DisplayName("Bug 2: generateSummary 携带完整消息内容")
	class GenerateSummaryTest {

		@Test
		@DisplayName("tool 消息的 responseData 进入摘要 prompt（而非空字符串）")
		void generateSummary_toolMessage_includesResponseData() {
			// 默认 maxChars=8000，responseData 短不触发 prune
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("摘要");

			// messages = [user(356000), tool(responseData="文件内容 ABC"), user(50),
			// assistant(50)]
			// tokens ≈ 89000 + 4 + 12 + 12 ≈ 89028 ∈ (81600, 91200] → 非 Layer 3
			// select keepStart=2 → toCompress = [user(0), tool(1)]
			// generateSummary 用 summarizableText 投影：tool 消息应拼 "[tool result] Read: 文件内容
			// ABC"
			ChatContextMessage toolMsg = ChatContextMessage.tool("call_1",
					List.of(new ChatContextMessage.ToolResponseRef("call_1", "Read", "文件内容 ABC")));
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), toolMsg, user("msg_u2", 50),
					assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("tool 消息的 responseData 应进入 prompt").contains("文件内容 ABC");
			// 投影格式为 "[tool result] <工具名>: <结果>"，而非旧 "[tool] <tokenSourceText>"
			assertThat(capturedPrompt).as("prompt 应含 [tool result] 标签 + 工具名 + responseData")
				.contains("[tool result] Read: 文件内容 ABC");
		}

		@Test
		@DisplayName("assistant 消息含 toolCalls 时 arguments 进入摘要 prompt")
		void generateSummary_assistantWithToolCalls_includesArguments() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("摘要");

			// messages = [user(356000), assistant(text="让我读取文件",
			// toolCalls=[{arguments='{"path":"test.txt"}'}]),
			// user(50), assistant(50)]
			// tokens ≈ 89000 + (7+20)/4 + 12 + 12 ≈ 89030 → ∈ (81600, 91200] → 非 Layer 3
			// select: tailTurns=1, turn1 tokens=26<=budget(8000) → keepStart=2
			// toCompress = [user(0), assistant(1)], recent = [user(2), assistant(3)]
			// generateSummary: summarizableText 投影为 "[assistant] 让我读取文件\n [tool call]
			// Read({"path":"test.txt"})"
			ChatContextMessage.ToolCallRef toolCall = new ChatContextMessage.ToolCallRef("call_1", "Read",
					"{\"path\":\"test.txt\"}");
			ChatContextMessage assistantWithToolCalls = ChatContextMessage.assistant("msg_a1", "让我读取文件",
					List.of(toolCall));
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), assistantWithToolCalls,
					user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("assistant text 应进入 prompt").contains("让我读取文件");
			assertThat(capturedPrompt).as("toolCalls 应以 [tool call] 标签投影").contains("[tool call] ");
			assertThat(capturedPrompt).as("toolCalls.arguments 应完整保留于 prompt").contains("{\"path\":\"test.txt\"}");
		}

		@Test
		@DisplayName("assistant 消息含 reasoning 时推理内容以 [reasoning] 标注进入摘要 prompt")
		void generateSummary_assistantWithReasoning_includesReasoning() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("摘要");

			// messages = [user(356000), assistant(text="让我读取文件",
			// reasoning="需要确认文件路径"), user(50), assistant(50)]
			// tokens ≈ 89000 + (7+8)/4 + 12 + 12 ≈ 89035 → ∈ (81600, 91200] → 非 Layer 3
			// select: tailTurns=1, turn1 tokens=26<=budget(8000) → keepStart=2
			// toCompress = [user(0), assistant(1)], recent = [user(2), assistant(3)]
			// generateSummary: summarizableText 投影为 "[assistant] 让我读取文件\n [reasoning]
			// 需要确认文件路径"（reasoning 是决策依据，属高价值上下文）
			ChatContextMessage assistantWithReasoning = ChatContextMessage.assistant("msg_a1", "让我读取文件")
				.withReasoning("rsn_key_1", "需要确认文件路径");
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), assistantWithReasoning,
					user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("assistant text 应进入 prompt").contains("让我读取文件");
			assertThat(capturedPrompt).as("reasoning 应以 [reasoning] 标签投影").contains("[reasoning] ");
			assertThat(capturedPrompt).as("reasoning 内容应进入 prompt").contains("需要确认文件路径");
		}

		@Test
		@DisplayName("tool 结果超过 summaryToolOutputMaxChars 时截断并保留截断标记")
		void generateSummary_toolResult_overMaxChars_truncates() {
			// summaryToolOutputMaxChars=30（默认 helper），超长 responseData 触发截断
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("摘要");

			// 超长 tool 结果（>30 字符），落在待压缩段（首个 user turn 内）。
			// 用 'z' 避免与 user('x')/assistant('y') 生成的消息文本冲突，确保 doesNotContain 判断准确。
			String longData = "z".repeat(100);
			ChatContextMessage toolMsg = ChatContextMessage.tool("call_1",
					List.of(new ChatContextMessage.ToolResponseRef("call_1", "Read", longData)));
			List<ChatContextMessage> messages = List.of(user("msg_u1", 356_000), toolMsg, user("msg_u2", 25),
					assistant("msg_a2", 25));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			// 保留头部 30 字符 + 截断标记，而非完整 100 字符
			assertThat(capturedPrompt).as("prompt 应含截断标记").contains("[工具结果已截断，省略 70 字符]");
			assertThat(capturedPrompt).as("prompt 不应含完整超长结果").doesNotContain(longData);
		}

	}

	// ============ 问题 3: previousSummary 剥离 COMPACTION_PREFIX ============

	@Nested
	@DisplayName("问题 3: resolveBoundary previousSummary 剥离前缀")
	class ResolveBoundaryTest {

		@Test
		@DisplayName("CompactionMessage.text 含 COMPACTION_PREFIX 时 previousSummary 剥离前缀")
		void resolveBoundary_previousSummary_stripsPrefix() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("新摘要");

			// messages = [compaction(COMPACTION_PREFIX + "实际摘要"), user(4100), user(50),
			// assistant(50)]
			// previousSummary 剥离前缀 → "实际摘要"（4 字符）
			// uncompressed = [user(356000), user(50), assistant(50)]
			// tokens ≈ 1 + 89000 + 12 + 12 ≈ 89025 ∈ (81600, 91200] → 非 Layer 3
			// select: tailTurns=1, turn1(start=1) tokens≈26<=budget → keepStart=1
			// toCompress = [user(356000)], recent = [user(50), assistant(50)]
			// generateSummary: previousSummary 非空 → 注入 <previous-summary> 标签
			List<ChatContextMessage> messages = List.of(
					ChatContextMessage.compaction("msg_c1", CompactionConstants.COMPACTION_PREFIX + "实际摘要"),
					user("msg_u1", 356_000), user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("prompt 应含 <previous-summary> 标签").contains("<previous-summary>");
			assertThat(capturedPrompt).as("prompt 应含剥离前缀后的摘要内容").contains("实际摘要");
			assertThat(capturedPrompt).as("prompt 不应含 COMPACTION_PREFIX 前缀文本")
				.doesNotContain(CompactionConstants.COMPACTION_PREFIX);
		}

		@Test
		@DisplayName("CompactionMessage.text 无前缀时 previousSummary 原样返回")
		void resolveBoundary_noPrefix_keepsOriginal() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("新摘要");

			// messages = [compaction("无前缀摘要"), user(356000), user(50), assistant(50)]
			// previousSummary = "无前缀摘要"（无前缀，原样返回）；累计 token > 81600 触发压缩
			List<ChatContextMessage> messages = List.of(ChatContextMessage.compaction("msg_c1", "无前缀摘要"),
					user("msg_u1", 356_000), user("msg_u2", 50), assistant("msg_a2", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					null);

			assertThat(result).as("应触发压缩").isPresent();
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("prompt 应含 <previous-summary> 标签").contains("<previous-summary>");
			assertThat(capturedPrompt).as("无前缀摘要应原样进入 prompt").contains("无前缀摘要");
		}

	}

	// ============ 对齐 opencode: keepStart==0 时全量重摘要 ============

	@Nested
	@DisplayName("对齐 opencode: keepStart==0 时全量重摘要收敛膨胀摘要")
	class KeepStartZeroTest {

		@Test
		@DisplayName("previousSummary 巨大 + uncompressed 全在 budget 内 → keepStart==0，head=全部触发压缩（而非跳过）")
		void compactIfNeeded_keepStartZero_triggersFullResummarize() {
			ChatSettings.Compaction config = compactionConfig(1, null, 5, List.of("Read"));
			when(businessConfigPort.current()).thenReturn(snapshot(config));
			ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
			when(hiddenAgentExecutor.execute(anyString(), promptCaptor.capture(), any())).thenReturn("收敛后的摘要");

			// 默认窗口：effectiveWindow = 128000 - max(32000, 20000) = 96000，
			// autoCompact = 96000 × 0.85 = 81600，hardLimit = 96000 × 0.95 = 91200，
			// budget = max(2000, min(8000, round(96000 × 0.25))) = 8000
			// previousSummary = 328000 字符 ≈ 82000 token（多次压缩累积的膨胀摘要）
			// uncompressed = [user(400), assistant(50)] ≈ 100 + 13 = 113 token
			// total tokens ≈ 82000 + 113 = 82113 ∈ (81600, 91200] → 非 Layer 3，进入 select
			// select: tailTurns=1, turn0(start=0,end=2) tokens=113 <= budget(8000) →
			// keepStart=0
			// 对齐 opencode select（keep.start===0 → head=全部）：head=全部未压缩消息重新摘要，
			// 以 <previous-summary> 为锚收敛膨胀的旧摘要，而非每轮空转到硬上限
			Runnable onStarted = mock(Runnable.class);
			List<ChatContextMessage> messages = List.of(
					ChatContextMessage.compaction("msg_c1",
							CompactionConstants.COMPACTION_PREFIX + "S".repeat(328_000)),
					user("msg_u1", 400), assistant("msg_a1", 50));

			Optional<CompactionResult> result = compactor.compactIfNeeded(messages, CompactionReason.AUTO, null, 0L,
					onStarted);

			assertThat(result).as("keepStart==0 时应触发压缩（head=全部重摘要）").isPresent();
			verify(onStarted).run();
			verify(hiddenAgentExecutor).execute(anyString(), anyString(), any());
			String capturedPrompt = promptCaptor.getValue();
			assertThat(capturedPrompt).as("膨胀摘要重摘要应以 <previous-summary> 锚定收敛").contains("<previous-summary>");
		}

	}

}
