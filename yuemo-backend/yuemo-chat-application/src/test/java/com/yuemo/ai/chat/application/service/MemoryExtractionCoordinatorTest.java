package com.yuemo.ai.chat.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage;
import com.yuemo.ai.chat.domain.model.chatcontext.ChatContextMessage.ToolResponseRef;

/**
 * {@link MemoryExtractionCoordinator} 记忆提取自检 —— 聚焦 `buildTurnExcerpt`（本次改造新增的摘录构建，
 * 非平凡逻辑：角色过滤 + 最近尾条截取 + 超长截断），逻辑一坏即报错，无需框架装配。
 * <p>
 * 覆盖：角色过滤（系统/工具剔除）、最近 10 条截取、空/全过滤、空白文本跳过、超长截取最近片段。
 * </p>
 */
class MemoryExtractionCoordinatorTest {

	/** 反射读取私有常量，避免测试硬编码与生产偏移 */
	private static int excerptMaxChars() {
		try {
			var field = MemoryExtractionCoordinator.class.getDeclaredField("EXCERPT_MAX_CHARS");
			field.setAccessible(true);
			return (int) field.get(null);
		}
		catch (Exception e) {
			throw new IllegalStateException("读取 EXCERPT_MAX_CHARS 失败", e);
		}
	}

	/** 反射读取摘录摘要行截断上限，避免测试硬编码与生产偏移 */
	private static int compactionExcerptMaxChars() {
		try {
			var field = MemoryExtractionCoordinator.class.getDeclaredField("COMPACTION_EXCERPT_MAX_CHARS");
			field.setAccessible(true);
			return (int) field.get(null);
		}
		catch (Exception e) {
			throw new IllegalStateException("读取 COMPACTION_EXCERPT_MAX_CHARS 失败", e);
		}
	}

	private static ChatContextMessage user(int i, String text) {
		return ChatContextMessage.user("u" + i, text);
	}

	private static ChatContextMessage assistant(int i, String text) {
		return ChatContextMessage.assistant("a" + i, text);
	}

	private static ChatContextMessage system(int i, String text) {
		return ChatContextMessage.system("s" + i, text);
	}

	private static ChatContextMessage tool(int i, String data) {
		return ChatContextMessage.tool("t" + i, List.of(new ToolResponseRef("tr" + i, "demo", data)));
	}

	private static ChatContextMessage compaction(int i, String summary) {
		return ChatContextMessage.compaction("c" + i, summary);
	}

	@Test
	@DisplayName("系统与工具消息被剔除，仅保留用户/助手/摘要")
	void filtersSystemAndTool() {
		var result = MemoryExtractionCoordinator
			.buildTurnExcerpt(List.of(user(1, "我决定后端用 PostgreSQL"), assistant(1, "收到，已采用 PostgreSQL"),
					system(1, "系统提示不参与提取"), tool(1, "工具结果不参与提取"), compaction(1, "早期已总结事项")));
		assertThat(result).contains("用户: 我决定后端用 PostgreSQL", "助手: 收到，已采用 PostgreSQL", "摘要: 早期已总结事项")
			.doesNotContain("系统提示", "工具结果");
	}

	@Test
	@DisplayName("超过最近 10 条时只保留尾部 10 条")
	void keepsLastTen() {
		List<ChatContextMessage> messages = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			messages.add(user(i, "msg-" + i));
		}
		var result = MemoryExtractionCoordinator.buildTurnExcerpt(messages);
		// 精确按行断言尾 10 条（msg-2..msg-11），避免子串误匹配（含 msg-1 的 msg-10/11）
		String[] lines = result.split("\\n");
		assertThat(lines).hasSize(10);
		for (int expect = 2; expect <= 11; expect++) {
			assertThat(lines[expect - 2]).isEqualTo("用户: msg-" + expect);
		}
	}

	@Test
	@DisplayName("空列表与全过滤（仅系统/工具）都返回空串")
	void emptyWhenNoCarrierMessage() {
		assertThat(MemoryExtractionCoordinator.buildTurnExcerpt(null)).isEmpty();
		assertThat(MemoryExtractionCoordinator.buildTurnExcerpt(List.of())).isEmpty();
		assertThat(MemoryExtractionCoordinator.buildTurnExcerpt(List.of(system(1, "系统提示"), tool(1, "工具结果")))).isEmpty();
	}

	@Test
	@DisplayName("空白文本消息不参与摘录，也不产生空行")
	void skipsBlankText() {
		var result = MemoryExtractionCoordinator
			.buildTurnExcerpt(List.of(user(1, "   "), ChatContextMessage.assistant("a1", ""), user(2, "记住用英文注释")));
		assertThat(result).isEqualTo("用户: 记住用英文注释");
	}

	@Test
	@DisplayName("单条角色转换：用户/助手/摘要加前缀，系统/工具为 null")
	void toExcerptLinePrefixes() {
		assertThat(MemoryExtractionCoordinator.toExcerptLine(user(1, "hi"))).isEqualTo("用户: hi");
		assertThat(MemoryExtractionCoordinator.toExcerptLine(assistant(1, "hi"))).isEqualTo("助手: hi");
		assertThat(MemoryExtractionCoordinator.toExcerptLine(compaction(1, "sum"))).isEqualTo("摘要: sum");
		assertThat(MemoryExtractionCoordinator.toExcerptLine(system(1, "x"))).isNull();
		assertThat(MemoryExtractionCoordinator.toExcerptLine(tool(1, "x"))).isNull();
	}

	@Test
	@DisplayName("超长摘录截断到 EXCERPT_MAX_CHARS，且保留最新片段结尾")
	void truncatesToMaxCharsKeepingLatest() {
		int max = excerptMaxChars();
		String paddedHead = "x".repeat(max); // 首条消息占满额度
		var result = MemoryExtractionCoordinator
			.buildTurnExcerpt(List.of(user(1, paddedHead), assistant(1, "最新结论-END")));
		assertThat(result).hasSize(max).endsWith("最新结论-END");
	}

	@Test
	@DisplayName("超长压缩摘要在摘录行中被截断并附标记（防照抄入记忆）")
	void truncatesLongCompactionAbstract() {
		int max = compactionExcerptMaxChars();
		var line = MemoryExtractionCoordinator.toExcerptLine(compaction(1, "y".repeat(max * 2)));
		assertThat(line).isEqualTo("摘要: " + "y".repeat(max) + "……（摘要截断，勿照抄）");
	}

	@Test
	@DisplayName("短摘要行不截断，保持原样")
	void keepsShortCompactionAbstract() {
		assertThat(MemoryExtractionCoordinator.toExcerptLine(compaction(1, "简短摘要"))).isEqualTo("摘要: 简短摘要");
	}

}