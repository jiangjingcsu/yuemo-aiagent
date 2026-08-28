package com.yuemo.ai.chat.domain.enums;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link ToolMode} 工具管理模式的单元测试。
 * <p>
 * 重点固化 {@link #directCallReminder} 的三模式反馈差异——未装载隐藏工具被 LLM 直接调用时，HIDDEN 引导两步中转
 * （SearchExtraTools + ExecuteExtraTool）、SEARCH 引导 SearchTools 装载后直接调用、ALL 报未注册，三者的引导
 * 路径必须互不混淆，作为 {@code ParallelToolCallingManager} 未注册回调兜底反馈的口径依据。
 * </p>
 */
class ToolModeTest {

	@Test
	@DisplayName("HIDDEN 模式引导两步中转执行")
	void hiddenDirectCallReminderGuidesTwoStepRelay() {
		String reminder = ToolMode.HIDDEN.directCallReminder("WebFetch");
		assertThat(reminder).contains("WebFetch");
		assertThat(reminder).contains("SearchExtraTools");
		assertThat(reminder).contains("ExecuteExtraTool");
		// 不引导 SearchTools 装载（HIDDEN 无动态装载语义）
		assertThat(reminder).doesNotContain("SearchTools");
		assertThat(reminder).doesNotContain("装载");
	}

	@Test
	@DisplayName("SEARCH 模式引导 SearchTools 装载后直接调用")
	void searchDirectCallReminderGuidesSearchToolsLoad() {
		String reminder = ToolMode.SEARCH.directCallReminder("WebFetch");
		assertThat(reminder).contains("WebFetch");
		assertThat(reminder).contains("SearchTools");
		assertThat(reminder).contains("装载");
		// 不引导两步中转元工具（SEARCH 无中转语义）
		assertThat(reminder).doesNotContain("SearchExtraTools");
		assertThat(reminder).doesNotContain("ExecuteExtraTool");
	}

	@Test
	@DisplayName("ALL 模式无隐藏工具，直接报未注册回调")
	void allDirectCallReminderReportsUnregistered() {
		String reminder = ToolMode.ALL.directCallReminder("WebFetch");
		assertThat(reminder).contains("WebFetch");
		assertThat(reminder).contains("未注册回调");
		assertThat(reminder).doesNotContain("SearchExtraTools");
		assertThat(reminder).doesNotContain("SearchTools");
	}

}