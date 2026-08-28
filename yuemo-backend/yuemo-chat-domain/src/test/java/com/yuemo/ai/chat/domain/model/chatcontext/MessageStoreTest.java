package com.yuemo.ai.chat.domain.model.chatcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.ChatMessageRole;
import com.yuemo.ai.chat.domain.model.capability.skill.ReferenceMarker;
import com.yuemo.ai.chat.domain.model.session.event.CompactionEnded;
import com.yuemo.ai.chat.domain.model.session.event.EventEnvelope;
import com.yuemo.ai.chat.domain.model.session.event.ReasoningEnded;
import com.yuemo.ai.chat.domain.model.session.event.SessionEvent;
import com.yuemo.ai.chat.domain.model.session.event.TextEnded;
import com.yuemo.ai.chat.domain.model.session.event.ToolResult;
import com.yuemo.ai.chat.domain.model.session.event.ToolResultsBudgeted;
import com.yuemo.ai.chat.domain.model.session.event.ToolStarted;
import com.yuemo.ai.chat.domain.model.session.event.ToolSuccess;
import com.yuemo.ai.chat.domain.model.session.event.Prompted;
import com.yuemo.ai.chat.domain.enums.InputMode;
import com.yuemo.ai.chat.domain.model.session.identity.PromptMessageId;
import com.yuemo.ai.chat.domain.model.session.identity.CompactionId;
import com.yuemo.ai.chat.domain.model.session.identity.EventId;
import com.yuemo.ai.chat.domain.model.session.identity.ReasoningId;
import com.yuemo.ai.chat.domain.model.session.identity.StepId;
import com.yuemo.ai.chat.domain.model.session.identity.TextId;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.model.session.identity.ToolCallId;
import com.yuemo.ai.chat.domain.model.session.identity.TurnId;
import com.yuemo.ai.chat.domain.model.session.message.ToolContent;
import com.yuemo.ai.chat.domain.model.session.message.ToolTextContent;

/**
 * {@link MessageStore} 单元测试。
 * <p>
 * 覆盖两类修复点：
 * </p>
 * <ul>
 * <li>Task 1：压缩消息格式一致性（{@link MessageStore#initializeWithCompaction} 与
 * {@link MessageStore#replaceByCompaction} 两条路径产出格式完全一致，均带 COMPACTION_PREFIX 前缀）</li>
 * <li>Task 3：{@link MessageStore#resolveToolName} fast-fail（映射 miss 抛
 * IllegalStateException）</li>
 * </ul>
 * <p>
 * 不启动 Spring 容器，纯领域模型测试。序列化器使用简单 lambda（不引入 Jackson）。
 * </p>
 */
@DisplayName("MessageStore 逻辑修复")
class MessageStoreTest {

	private static final Instant T1 = Instant.parse("2026-07-26T03:36:01Z");

	private static final SessionId SESSION_ID = SessionId.of("ses_test");

	private static final TurnId TURN_ID = TurnId.of("turn_1");

	/** 压缩消息前缀（与 MessageStore.COMPACTION_PREFIX 保持一致，用于断言） */
	private static final String COMPACTION_PREFIX = "以下是之前对话的历史摘要：\n\n";

	/** 创建 MessageStore，使用最简 lambda 作为序列化器（不引入 Jackson 依赖） */
	private static MessageStore newStore() {
		return new MessageStore(m -> m.toString(), Object::toString);
	}

	/**
	 * 构造 EventEnvelope（workspaceId 为 null，applyEvents 不关心该字段；seq 非 null，applyEvents 依赖
	 * seq）
	 */
	private static EventEnvelope envelope(SessionEvent event, long seq) {
		return new EventEnvelope(EventId.of("evt_" + seq), "test", event, seq, null);
	}

	// ============ Task 1：压缩消息格式一致性 ============

	@Nested
	@DisplayName("Task 1: 压缩消息格式一致性")
	class CompactionFormatTest {

		@Test
		@DisplayName("initializeWithCompaction 后 messages 首条为 compaction 消息且 text 以 COMPACTION_PREFIX 开头")
		void initializeWithCompaction_addsPrefix() {
			MessageStore store = newStore();
			CompactionEnded lastCompaction = new CompactionEnded(SESSION_ID, TURN_ID, null,
					CompactionId.of("cmsg_compaction_1"), "auto", "历史摘要正文", null, T1);

			store.initializeWithCompaction(lastCompaction);

			List<ChatContextMessage> msgs = store.messages();
			assertThat(msgs).hasSize(1);
			assertThat(msgs.get(0).role()).isEqualTo(ChatMessageRole.COMPACTION);
			assertThat(msgs.get(0).text()).startsWith(COMPACTION_PREFIX);
			assertThat(msgs.get(0).text()).isEqualTo(COMPACTION_PREFIX + "历史摘要正文");
		}

		@Test
		@DisplayName("replaceByCompaction 后 messages 首条 compaction 消息 text 以 COMPACTION_PREFIX 开头")
		void replaceByCompaction_addsPrefix() {
			MessageStore store = newStore();

			store.replaceByCompaction(CompactionId.of("cmsg_compaction_1"), "压缩后的摘要", List.of());

			List<ChatContextMessage> msgs = store.messages();
			assertThat(msgs).hasSize(1);
			assertThat(msgs.get(0).role()).isEqualTo(ChatMessageRole.COMPACTION);
			assertThat(msgs.get(0).text()).startsWith(COMPACTION_PREFIX);
			assertThat(msgs.get(0).text()).isEqualTo(COMPACTION_PREFIX + "压缩后的摘要");
		}

		@Test
		@DisplayName("两条路径产出 compaction 消息文本完全一致（给同样的 summary 输入）")
		void compactionFormatConsistent() {
			String summary = "同样的摘要内容";
			MessageStore storeA = newStore();
			storeA.initializeWithCompaction(new CompactionEnded(SESSION_ID, TURN_ID, null, CompactionId.of("cmsg_c1"),
					"auto", summary, null, T1));

			MessageStore storeB = newStore();
			storeB.replaceByCompaction(CompactionId.of("cmsg_c1"), summary, List.of());

			assertThat(storeA.messages().get(0).text()).isEqualTo(storeB.messages().get(0).text());
		}

	}

	// ============ Task 3：resolveToolName fast-fail ============

	@Nested
	@DisplayName("Task 3: resolveToolName fast-fail")
	class ResolveToolNameTest {

		@Test
		@DisplayName("未先 ToolStarted 直接 ToolSuccess，抛 IllegalStateException")
		void resolveToolName_miss_throwsIllegalStateException() {
			MessageStore store = newStore();
			ToolSuccess orphanSuccess = new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_1"),
					ToolCallId.of("call_orphan"), "bash",
					new ToolResult(null, List.<ToolContent>of(new ToolTextContent("x")), List.of()), null, T1);

			assertThatThrownBy(() -> store.applyEvents(List.of(envelope(orphanSuccess, 1))))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("call_orphan");
		}

		@Test
		@DisplayName("ToolStarted 后 ToolSuccess 正常返回工具名（通过 tool 响应消息的 name 字段间接验证）")
		void resolveToolName_hit_returnsToolName() {
			MessageStore store = newStore();
			store.applyEvents(List.of(
					envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
							Map.of("cmd", "ls"), null, T1), 1),
					envelope(new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
							new ToolResult(null, List.<ToolContent>of(new ToolTextContent("file1")), List.of()), null,
							T1), 2)));

			List<ChatContextMessage> msgs = store.messages();
			// 最后一条是 tool 响应消息，其 name 字段应为真实工具名 "bash"
			ChatContextMessage toolMsg = msgs.get(msgs.size() - 1);
			assertThat(toolMsg.role()).isEqualTo(ChatMessageRole.TOOL);
			assertThat(toolMsg.toolResponses()).hasSize(1);
			assertThat(toolMsg.toolResponses().get(0).name()).isEqualTo("bash");
			assertThat(toolMsg.toolResponses().get(0).responseData()).isEqualTo("file1");
		}

	}

	// ============ Layer 0 预算裁剪：重启一致性 ============

	@Nested
	@DisplayName("Layer 0 预算裁剪重启一致性")
	class ToolResultsBudgetedReplayTest {

		/** 构造一对 ToolStarted + ToolSuccess（大结果，触发预算裁剪） */
		private static List<EventEnvelope> toolEvents(String callId, String tool, String resultText, long seq) {
			return List.of(
					envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_" + seq), ToolCallId.of(callId), tool,
							Map.of("k", "v"), null, T1), seq),
					envelope(new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_" + seq), ToolCallId.of(callId), tool,
							new ToolResult(null, List.<ToolContent>of(new ToolTextContent(resultText)), List.of()),
							null, T1), seq + 1));
		}

		@Test
		@DisplayName("运行时 markToolResultsBudgeted 与重启回放 ToolResultsBudgeted 产出一致（大结果替换为 preview）")
		void budgetedPreview_replay_consistentWithRuntime() {
			// 大工具结果：原文超长，运行时被预算裁剪替换为 preview
			String bigResult = "这是超大工具结果，包含大量内容……".repeat(200);
			String preview = "[文件已落盘] /tmp/tool-output/call_1.txt（前 100 字预览）";

			// 运行时：ToolStarted + ToolSuccess 投影完整原文 → markToolResultsBudgeted 替换 preview
			MessageStore runtime = newStore();
			runtime.applyEvents(toolEvents("call_1", "bash", bigResult, 1));
			runtime.markToolResultsBudgeted(Map.of("call_1", preview), T1.toEpochMilli());

			// 重启回放：同一事件流 + 新增 ToolResultsBudgeted durable 事件，applyEvents 恢复 preview
			MessageStore replayed = newStore();
			replayed.applyEvents(List.of(
					envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
							Map.of("k", "v"), null, T1), 1),
					envelope(
							new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
									new ToolResult(null, List.<ToolContent>of(new ToolTextContent(bigResult)),
											List.of()),
									null, T1),
							2),
					envelope(new ToolResultsBudgeted(SESSION_ID, TURN_ID, Map.of("call_1", preview), T1), 3)));

			// 两者最终 LLM 视图完全一致：tool 消息 responseData 均为 preview
			assertThat(runtime.messages()).isEqualTo(replayed.messages());
			ChatContextMessage runtimeTool = runtime.messages().get(runtime.messages().size() - 1);
			assertThat(runtimeTool.role()).isEqualTo(ChatMessageRole.TOOL);
			assertThat(runtimeTool.toolResponses().get(0).responseData()).isEqualTo(preview);
		}

		@Test
		@DisplayName("多工具输出：仅预算超限的替换为 preview，其余保留原文（重启回放一致）")
		void multiToolOutput_replay_consistentWithRuntime() {
			// 三个工具：call_1/call_3 超大（被预算裁剪），call_2 正常（保留原文）
			String big1 = "第一个超大结果……".repeat(300);
			String big3 = "第三个超大结果……".repeat(300);
			String small2 = "grep 命中了 3 行普通结果";
			String preview1 = "[落盘] /tmp/tool-output/call_1.txt（preview）";
			String preview3 = "[落盘] /tmp/tool-output/call_3.txt（preview）";

			List<EventEnvelope> runtimeEvents = new java.util.ArrayList<>();
			runtimeEvents.addAll(toolEvents("call_1", "bash", big1, 1));
			runtimeEvents.addAll(toolEvents("call_2", "grep", small2, 3));
			runtimeEvents.addAll(toolEvents("call_3", "bash", big3, 5));

			// 运行时：投影全部原文，再对 call_1/call_3 做预算裁剪
			MessageStore runtime = newStore();
			runtime.applyEvents(runtimeEvents);
			runtime.markToolResultsBudgeted(Map.of("call_1", preview1, "call_3", preview3), T1.toEpochMilli());

			// 重启回放：事件流尾部追加一条 ToolResultsBudgeted（含 call_1/call_3 的 preview）
			MessageStore replayed = newStore();
			List<EventEnvelope> replayEvents = new java.util.ArrayList<>(runtimeEvents);
			replayEvents.add(envelope(
					new ToolResultsBudgeted(SESSION_ID, TURN_ID, Map.of("call_1", preview1, "call_3", preview3), T1),
					7));
			replayed.applyEvents(replayEvents);

			// 两者最终 LLM 视图完全一致
			assertThat(replayed.messages()).isEqualTo(runtime.messages());

			// 逐条断言：TOOL 消息 call_1→preview1、call_2→原文 small2、call_3→preview3
			List<ChatContextMessage> msgs = replayed.messages();
			assertThat(msgs).hasSize(6); // 3 × (assistant toolCalls + tool response)
			Map<String, String> callIdToResponse = new java.util.HashMap<>();
			for (ChatContextMessage m : msgs) {
				if (m.role() == ChatMessageRole.TOOL && !m.toolResponses().isEmpty()) {
					callIdToResponse.put(m.toolResponses().get(0).id(), m.toolResponses().get(0).responseData());
				}
			}
			assertThat(callIdToResponse).containsEntry("call_1", preview1)
				.containsEntry("call_2", small2)
				.containsEntry("call_3", preview3);
		}

	}

	// ============ 用户输入 LLM 视图组装（user_input 包装 + system-reminder 条目） ============
	// ponytail: 本项目 surefire 不执行 @Nested 内的测试（MessageStoreTest 历史 Tests run: 0 的根因），
	// 因此组装测试写在顶层。历史 @Nested 测试不跑是预先存在问题，此处不修。

	@Test
	@DisplayName("voice 消息：user_input 原文 + reminder 含语音两条目 + skill 通用提醒，无技能引用条目")
	void voiceMessage_wrappedWithVoiceContext() {
		MessageStore store = newStore();
		Prompted prompted = new Prompted(SESSION_ID, TURN_ID, PromptMessageId.of("msg_u1"), "今天天气怎么样", List.of(),
				Map.of(), List.of(), InputMode.VOICE, T1);

		store.applyEvents(List.of(envelope(prompted, 1)));

		List<ChatContextMessage> msgs = store.messages();
		assertThat(msgs).hasSize(1);
		String text = msgs.get(0).text();
		assertThat(text).startsWith("<user_input>\n今天天气怎么样\n</user_input>");
		assertThat(text).contains("<system-reminder>");
		// 语音两条目（来源属性在前）
		assertThat(text).contains("语音输入转写");
		assertThat(text).contains("口语化");
		// skill 通用提醒每条必有
		assertThat(text).contains("Skill 工具");
		// 无技能引用 → 不出现引用详情条目
		assertThat(text).doesNotContain("用户引用了技能");
		// 语音条目在 skill 通用提醒之前（先理解输入，再任务指引）
		assertThat(text.indexOf("语音输入转写")).isLessThan(text.indexOf("Skill 工具"));
	}

	@Test
	@DisplayName("text 消息：user_input 原文 + reminder 仅含 skill 通用提醒（无语音条目）")
	void textMessage_wrappedWithUserInputOnly() {
		MessageStore store = newStore();
		Prompted prompted = new Prompted(SESSION_ID, TURN_ID, PromptMessageId.of("msg_u2"), "今天天气怎么样", List.of(),
				Map.of(), List.of(), InputMode.TEXT, T1);

		store.applyEvents(List.of(envelope(prompted, 1)));

		assertThat(store.messages()).hasSize(1);
		String text = store.messages().get(0).text();
		assertThat(text).startsWith("<user_input>\n今天天气怎么样\n</user_input>\n\n<system-reminder>\n");
		assertThat(text).endsWith("</system-reminder>");
		assertThat(text).contains("Skill 工具");
		assertThat(text).doesNotContain("语音");
	}

	@Test
	@DisplayName("引用技能：user_input 内标记替换为短引用，reminder 含技能详情条目")
	void skillReferencedMessage_shortRefInsideAndDetailInReminder() {
		MessageStore store = newStore();
		String marker = ReferenceMarker.renderSkill("pdf-tools");
		String prompt = marker + " 帮我合并这两个文件";
		Prompted prompted = new Prompted(SESSION_ID, TURN_ID, PromptMessageId.of("msg_u4"), prompt, List.of(),
				Map.of("pdf-tools", "合并与拆分 PDF 文件"), List.of(), InputMode.TEXT, T1);

		store.applyEvents(List.of(envelope(prompted, 1)));

		assertThat(store.messages()).hasSize(1);
		String text = store.messages().get(0).text();
		// user_input 内：标记 → 短引用，不内联描述（标签内保持用户原话语义）
		assertThat(text).startsWith("<user_input>\n[技能: pdf-tools] 帮我合并这两个文件\n</user_input>");
		assertThat(text).doesNotContain(ReferenceMarker.TAG_NAME);
		// reminder 内：技能详情条目
		assertThat(text).contains("用户引用了技能「pdf-tools」：合并与拆分 PDF 文件。请使用该技能处理本次请求");
	}

	@Test
	@DisplayName("null inputMode（旧事件反序列化兜底 TEXT）：同 text 布局")
	void nullInputMode_fallsBackToText() {
		// 旧事件 JSON 无 inputMode 字段时 Jackson 传 null，Prompted compact 构造器兜底 TEXT
		Prompted legacy = new Prompted(SESSION_ID, TURN_ID, PromptMessageId.of("msg_u3"), "旧消息", List.of(), Map.of(),
				List.of(), null, T1);
		assertThat(legacy.inputMode()).isEqualTo(InputMode.TEXT);

		MessageStore store = newStore();
		store.applyEvents(List.of(envelope(legacy, 1)));
		String text = store.messages().get(0).text();
		assertThat(text).startsWith("<user_input>\n旧消息\n</user_input>\n\n<system-reminder>\n");
		assertThat(text).doesNotContain("语音");
	}

	// ============ 推理内容关联（DeepSeek 思考模式工具调用段完整回传） ============

	@Test
	@DisplayName("工具 turn 收尾纯文本 step：ReasoningEnded 的推理挂到 TextEnded 消息上")
	void toolTurnFinalTextStep_attachesPendingReasoning() {
		MessageStore store = newStore();
		// step_1：思考 -> 工具调用（reasoning + toolCalls 合一）
		// step_2：思考 -> 纯文本收尾（无 ToolStarted，推理应挂到 TextEnded 消息上）
		store.applyEvents(List.of(
				envelope(new ReasoningEnded(SESSION_ID, TURN_ID, StepId.of("step_1"), ReasoningId.of("rsn_1"),
						"reasoningContent", "思考调用工具", T1), 1),
				envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
						Map.of("cmd", "ls"), null, T1), 2),
				envelope(new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
						new ToolResult(null, List.<ToolContent>of(new ToolTextContent("file1")), List.of()), null, T1),
						3),
				envelope(new ReasoningEnded(SESSION_ID, TURN_ID, StepId.of("step_2"), ReasoningId.of("rsn_2"),
						"reasoningContent", "思考最终答案", T1), 4),
				envelope(new TextEnded(SESSION_ID, TURN_ID, StepId.of("step_2"), TextId.of("txt_2"), "最终答案", T1), 5)));

		List<ChatContextMessage> msgs = store.messages();
		assertThat(msgs).hasSize(3); // assistant(toolCalls) + tool 响应 + assistant(text)
		// step_1 工具调用消息带推理（既有行为）
		assertThat(msgs.get(0).reasoning()).isEqualTo("思考调用工具");
		// step_2 收尾纯文本消息也带推理（DeepSeek 要求工具调用段所有 assistant 完整回传）
		ChatContextMessage finalText = msgs.get(2);
		assertThat(finalText.role()).isEqualTo(ChatMessageRole.ASSISTANT);
		assertThat(finalText.text()).isEqualTo("最终答案");
		assertThat(finalText.reasoning()).isEqualTo("思考最终答案");
		assertThat(finalText.reasoningKey()).isEqualTo("reasoningContent");
	}

	@Test
	@DisplayName("同 step 的 TextEnded 先消费推理缓存，ToolStarted 合并 toolCalls 后 reasoning 保留")
	void sameStepTextThenTool_reasoningPreservedAfterMerge() {
		MessageStore store = newStore();
		// 事件时序：ReasoningEnded -> TextEnded -> ToolStarted（同一 step，text 与 toolCalls 合一）
		store.applyEvents(List.of(
				envelope(new ReasoningEnded(SESSION_ID, TURN_ID, StepId.of("step_1"), ReasoningId.of("rsn_1"),
						"reasoningContent", "先说明再调工具", T1), 1),
				envelope(new TextEnded(SESSION_ID, TURN_ID, StepId.of("step_1"), TextId.of("txt_1"), "我先查一下", T1), 2),
				envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
						Map.of("cmd", "ls"), null, T1), 3)));

		List<ChatContextMessage> msgs = store.messages();
		// 合并语义：text + toolCalls + reasoning 合并为一条 assistant 消息（首条）。
		// 该 ToolStarted 之后的 ToolSuccess/ToolFailed 未到达（测试只投影了合并所需的事件），按 Task 6
		// 悬空修复读路径会把首条之后的 toolCall 合成取消响应 → 共 2 条
		assertThat(msgs).hasSize(2);
		ChatContextMessage merged = msgs.get(0);
		assertThat(merged.role()).isEqualTo(ChatMessageRole.ASSISTANT);
		assertThat(merged.text()).isEqualTo("我先查一下");
		assertThat(merged.toolCalls()).hasSize(1);
		assertThat(merged.reasoning()).isEqualTo("先说明再调工具");
		// 尾部：call_1 无配对终端事件，读时合成「已取消」tool 响应（Task 6 语义）
		assertThat(msgs.get(1).role()).isEqualTo(ChatMessageRole.TOOL);
		assertThat(msgs.get(1).toolResponses().get(0).id()).isEqualTo("call_1");
		assertThat(msgs.get(1).toolResponses().get(0).responseData()).contains("取消");
	}

	// ============ 悬空 tool_calls 读路径修复 ============

	@Nested
	@DisplayName("取消场景: 悬空 tool call 读时合成响应")
	class DanglingToolCallRepairTest {

		@Test
		@DisplayName("ToolStarted 无终端事件时 messages() 合成取消 tool 响应（消息序列闭合）")
		void danglingToolCallSynthesizesCancelledResponse() {
			MessageStore store = newStore();
			// 用户取消场景：ToolStarted 已投影（assistant toolCalls 进 MessageStore），
			// 但终端事件（ToolSuccess/ToolFailed）因 turn 已终结被防护层跳过
			store.applyEvents(List.of(envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"),
					ToolCallId.of("call_1"), "bash", Map.of("command", "sleep 30"), null, T1), 1)));

			List<ChatContextMessage> msgs = store.messages();

			// 断言：末尾追加了一条合成的 TOOL 消息，callId 配对、文案含「取消」
			assertThat(msgs).hasSize(2);
			ChatContextMessage toolMsg = msgs.get(1);
			assertThat(toolMsg.role()).isEqualTo(ChatMessageRole.TOOL);
			assertThat(toolMsg.toolResponses()).hasSize(1);
			assertThat(toolMsg.toolResponses().get(0).id()).isEqualTo("call_1");
			assertThat(toolMsg.toolResponses().get(0).name()).isEqualTo("bash");
			assertThat(toolMsg.toolResponses().get(0).responseData()).contains("取消");
		}

		@Test
		@DisplayName("ToolStarted + ToolSuccess 配对完整时不合成（原行为不变）")
		void pairedToolCallNotRepaired() {
			MessageStore store = newStore();
			store.applyEvents(List.of(
					envelope(new ToolStarted(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
							Map.of("command", "echo hi"), null, T1), 1),
					envelope(
							new ToolSuccess(SESSION_ID, TURN_ID, StepId.of("step_1"), ToolCallId.of("call_1"), "bash",
									new ToolResult(null, List.of(new ToolTextContent("hi")), List.of()), null, T1),
							2)));

			List<ChatContextMessage> msgs = store.messages();

			// 配对完整：assistant(toolCalls) + tool(响应) 共 2 条，无追加
			assertThat(msgs).hasSize(2);
			assertThat(msgs.get(1).role()).isEqualTo(ChatMessageRole.TOOL);
			assertThat(msgs.get(1).toolResponses().get(0).responseData()).isEqualTo("hi");
		}

	}

}
