package com.yuemo.ai.chat.domain.model.channel.lark;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import com.yuemo.ai.chat.domain.port.channel.LarkInboundMessage;
import com.yuemo.ai.chat.domain.port.channel.LarkTransport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link LarkReplyAggregator} 单元测试：文本聚合 + 节流 patch + flush 降级发送。
 * <p>
 * 通过记录式假 transport 断言出站调用，不依赖真实时钟：节流用 0（每次都 patch）与极大值（仅首次 patch）两个极端验证 节流边界。
 * </p>
 */
@DisplayName("LarkReplyAggregator 回复累加器")
class LarkReplyAggregatorTest {

	/** 记录式假 transport：记录 sendText / patchText / patchProcess / sendError 调用，忽略入站回调。 */
	private static final class FakeTransport implements LarkTransport {

		private final List<String> sentTexts = new ArrayList<>();

		private final List<String> patchedTexts = new ArrayList<>();

		private final List<String> patchedProcesses = new ArrayList<>();

		private final List<String> patchedUserInputs = new ArrayList<>();

		private final List<String> fileViewButtons = new ArrayList<>();

		private final List<String> fileViewContents = new ArrayList<>();

		private int sendTextCalls = 0;

		@Override
		public void start(Consumer<LarkInboundMessage> onMessage) {
			// 忽略
		}

		@Override
		public void setOnCardAction(Function<LarkCardAction, Optional<LarkSwitchCardData>> onCardAction) {
			// 忽略
		}

		@Override
		public void stop() {
			// 忽略
		}

		@Override
		public String sendText(String chatId, String text) {
			sendTextCalls++;
			sentTexts.add(chatId + ":" + text);
			return "msg-" + sendTextCalls;
		}

		@Override
		public void patchText(String messageId, String text) {
			patchedTexts.add(messageId + ":" + text);
		}

		@Override
		public void patchProcess(String messageId, String processText) {
			patchedProcesses.add(messageId + ":" + processText);
		}

		@Override
		public void patchUserInput(String cardId, String userInput) {
			patchedUserInputs.add(cardId + "|" + userInput);
		}

		@Override
		public void sendError(String chatId, String text) {
			sentTexts.add(chatId + "!" + text);
		}

		@Override
		public void sendBindGuideCard(String chatId, List<LarkBindOption> options) {
			sentTexts.add(chatId + "#guide:" + options.size());
		}

		@Override
		public String sendSwitchCard(String chatId, LarkSwitchCardData data) {
			sentTexts.add(chatId + "#switch");
			return "card-switch";
		}

		@Override
		public String appendPermissionButton(String cardId, String callId, String tool, String askId,
				String sessionId) {
			return "perm_" + callId;
		}

		@Override
		public void updatePermissionButton(String cardId, String elementId, boolean allowed) {
			// 忽略（聚合器单测不关注权限按钮组件级更新）
		}

		@Override
		public String appendFileViewButton(String cardId, String fileRef, String displayName) {
			fileViewButtons.add(cardId + "|" + fileRef + "|" + displayName);
			return "file_" + fileRef;
		}

		@Override
		public void sendFileViewContent(String chatId, String path, String fileName) {
			fileViewContents.add(chatId + "@" + path + ":" + fileName);
		}

		@Override
		public String appendCardImage(String cardId, String path, String displayName) {
			return null;
		}

	}

	@Nested
	@DisplayName("节流 patch")
	class ThrottledPatch {

		@Test
		@DisplayName("节流为 0 时每个 delta 都 patch")
		void zeroThrottlePatchesEveryDelta() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.attach("msg-1");

			aggregator.appendAndMaybePatch("你", 0L);
			aggregator.appendAndMaybePatch("好", 0L);

			assertThat(transport.patchedTexts).containsExactly("msg-1:你", "msg-1:你好");
		}

		@Test
		@DisplayName("节流间隔内增量不 patch，flush 补最终文本")
		void longThrottleOnlyFirstPatchThenFlush() throws Exception {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.attach("msg-1");

			aggregator.appendAndMaybePatch("你", 1000L);
			// 间隔远小于节流阈值（1s）——第二个 delta 不应触发 patch
			Thread.sleep(20);
			aggregator.appendAndMaybePatch("好", 1000L);
			aggregator.flush();

			assertThat(transport.patchedTexts).containsExactly("msg-1:你", "msg-1:你好");
		}

		@Test
		@DisplayName("未 attach 占位卡时 append 不产生任何出站调用")
		void noMessageIdNoCall() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);

			aggregator.appendAndMaybePatch("你", 0L);

			assertThat(transport.patchedTexts).isEmpty();
			assertThat(transport.sentTexts).isEmpty();
		}

	}

	@Nested
	@DisplayName("flush 冲刷")
	class Flush {

		@Test
		@DisplayName("有占位卡时 flush patch 最终文本")
		void flushPatchesFinal() throws Exception {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.attach("msg-9");
			aggregator.appendAndMaybePatch("结", 1000L);
			// 间隔远小于节流阈值——第二个 delta 不触发 patch，flush 时才补全
			Thread.sleep(20);
			aggregator.appendAndMaybePatch("束", 1000L);

			aggregator.flush();

			assertThat(transport.patchedTexts).containsExactly("msg-9:结", "msg-9:结束");
		}

		@Test
		@DisplayName("无占位卡且文本非空时降级 sendText")
		void flushDegradesToSendText() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.appendAndMaybePatch("早退文本", 0L);

			aggregator.flush();

			assertThat(transport.sentTexts).containsExactly("chat-1:早退文本");
			assertThat(transport.patchedTexts).isEmpty();
		}

		@Test
		@DisplayName("无占位卡且文本为空时不产生任何调用")
		void flushEmptyNoCall() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);

			aggregator.flush();

			assertThat(transport.sentTexts).isEmpty();
			assertThat(transport.patchedTexts).isEmpty();
		}

	}

	@Nested
	@DisplayName("双区聚合")
	class DualZone {

		@Test
		@DisplayName("appendProcess 立即 patch 过程区，不触发正文 patch")
		void processLinePatchesProcessZoneOnly() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.attach("msg-1");

			aggregator.appendProcess("🔧 调用 Bash");

			assertThat(transport.patchedProcesses).containsExactly("msg-1:🔧 调用 Bash\n");
			assertThat(transport.patchedTexts).isEmpty();
		}

		@Test
		@DisplayName("过程区与正文区互不覆盖，flush 各自补全")
		void zonesIndependentAndFlushCompletesBoth() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);
			aggregator.attach("msg-9");

			aggregator.appendProcess("🔧 调用 Bash");
			aggregator.appendAndMaybePatch("你", 1000L);
			// 间隔远小于节流阈值——第二个正文增量不立即 patch，flush 时才补全
			aggregator.appendProcess("✅ Bash 完成");
			aggregator.appendAndMaybePatch("好", 1000L);
			aggregator.flush();

			assertThat(transport.patchedProcesses).containsExactly("msg-9:🔧 调用 Bash\n",
					"msg-9:🔧 调用 Bash\n✅ Bash 完成\n");
			assertThat(transport.patchedTexts).containsExactly("msg-9:你", "msg-9:你好");
		}

		@Test
		@DisplayName("无占位卡时 flush 把过程区与正文区拼接后降级 sendText")
		void flushWithoutCardCombinesZones() {
			FakeTransport transport = new FakeTransport();
			LarkReplyAggregator aggregator = new LarkReplyAggregator("chat-1", transport);

			aggregator.appendProcess("🔧 调用 Bash");
			aggregator.appendAndMaybePatch("早退文本", 0L);
			aggregator.flush();

			assertThat(transport.sentTexts).containsExactly("chat-1:🔧 调用 Bash\n早退文本");
			assertThat(transport.patchedProcesses).isEmpty();
			assertThat(transport.patchedTexts).isEmpty();
		}

	}

	@Nested
	@DisplayName("用户输入与工具行状态")
	class UserInputAndToolLine {

		@Test
		@DisplayName("用户输入补发到独立元素，工具行按 start/end 状态渲染")
		void userInputAndToolLineStateRender() {
			FakeTransport ft = new FakeTransport();
			LarkReplyAggregator agg = new LarkReplyAggregator("chat1", ft);
			agg.attach("card1");
			agg.attachUserInput("帮我查天气");
			assertThat(ft.patchedUserInputs).containsExactly("card1|> 你：帮我查天气");

			agg.appendProcessStart("call_1", "Bash");
			assertThat(ft.patchedProcesses).last().asString().contains("⏳ Bash");

			agg.appendProcessEnd("call_1", "Bash", true, null);
			assertThat(ft.patchedProcesses).last().asString().contains("✅ Bash");

			agg.appendProcessEnd("call_1", "Bash", false, "超时");
			assertThat(ft.patchedProcesses).last().asString().contains("❌ Bash");
		}

		@Test
		@DisplayName("同名工具按 callId 各自成行，状态互不覆盖")
		void sameToolDifferentCallIdsStaySeparateRows() {
			FakeTransport ft = new FakeTransport();
			LarkReplyAggregator agg = new LarkReplyAggregator("chat1", ft);
			agg.attach("card1");

			// 两次 websearch：第二次 start 不应覆盖第一次的行
			agg.appendProcessStart("call_a", "websearch");
			agg.appendProcessStart("call_b", "websearch");
			assertThat(ft.patchedProcesses).last().asString().contains("⏳ websearch");
			assertThat(ft.patchedProcesses).last().asString().contains("⏳ websearch");

			// 两行独立存在（按 callId 分行），且都显示工具名 websearch
			String rendered = ft.patchedProcesses.get(ft.patchedProcesses.size() - 1);
			assertThat(rendered).contains("websearch");

			// 第一次完成只影响自己的行，第二次仍运行中
			agg.appendProcessEnd("call_a", "websearch", true, null);
			String afterEnd = ft.patchedProcesses.get(ft.patchedProcesses.size() - 1);
			// 两行 websearch 都在（未被合并成一行）
			assertThat(afterEnd).contains("✅ websearch");
			assertThat(afterEnd).contains("⏳ websearch");
		}

		@Test
		@DisplayName("过程区按事件到达顺序渲染：纯文本行插入到工具行之间的实际位置，而非恒在工具行之前")
		void processLinesKeepEventOrderWhenInterleaved() {
			FakeTransport ft = new FakeTransport();
			LarkReplyAggregator agg = new LarkReplyAggregator("chat1", ft);
			agg.attach("card1");

			// 事件交错：工具A start → 委派行 → 工具A end（同位置翻转 done）→ 提示行 → 工具B start
			agg.appendProcessStart("call_a", "Bash");
			agg.appendProcess("🤖 委派子agent：research");
			agg.appendProcessEnd("call_a", "Bash", true, null);
			agg.appendProcess("⚠️ 等待权限确认：Write");
			agg.appendProcessStart("call_b", "Bash");

			String rendered = ft.patchedProcesses.get(ft.patchedProcesses.size() - 1);
			// 单行状态翻转设计：call_a 位置最终为 done，其后接委派/权限纯文本行，再接 call_b 运行中
			// 核心验证点：纯文本行不再恒在工具行之前，而是按插入位置与工具行混排
			assertThat(rendered.split("\\n")).containsExactly("card1:✅ Bash 完成", "🤖 委派子agent：research",
					"⚠️ 等待权限确认：Write", "⏳ Bash 运行中");
		}

		@Test
		@DisplayName("有卡且过程区 dirty 时，flush 补发的完整过程区包含工具行（不清空工具行）")
		void flushWithCardAndDirtyProcessKeepsToolLines() {
			FakeTransport ft = new FakeTransport();
			LarkReplyAggregator agg = new LarkReplyAggregator("chat1", ft);
			// 无卡时先登记工具行 -> 过程区 dirty 且未出站
			agg.appendProcessStart("call_1", "Bash");
			assertThat(ft.patchedProcesses).isEmpty();
			// 后补占位卡，flush 补发完整过程区（应含工具行状态，而非仅纯文本行）
			agg.attach("card1");
			agg.flush();
			assertThat(ft.patchedProcesses).last().asString().contains("⏳ Bash");
		}

		@Test
		@DisplayName("无占位卡降级发送时，拼接文本包含工具行历史（含失败状态）")
		void flushWithoutCardKeepsToolLines() {
			FakeTransport ft = new FakeTransport();
			LarkReplyAggregator agg = new LarkReplyAggregator("chat1", ft);
			agg.appendProcessStart("call_1", "Bash");
			agg.appendProcessEnd("call_1", "Bash", false, "x");
			agg.flush();
			assertThat(ft.sentTexts).anyMatch(s -> s.contains("❌ Bash"));
			assertThat(ft.patchedProcesses).isEmpty();
		}

	}

}
