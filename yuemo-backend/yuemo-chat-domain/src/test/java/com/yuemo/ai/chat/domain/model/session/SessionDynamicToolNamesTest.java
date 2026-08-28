package com.yuemo.ai.chat.domain.model.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.model.workspace.Workspace;

/**
 * Session.replaceDynamicToolNames 测试 —— 验证动态工具名单的存储、并集兜底与变化检测。
 * <p>
 * 去重/保序规则内聚在领域对象 ToolStore（见 ToolStoreTest），本类验证 Session 作为聚合根 以 ToolStore
 * 产出的名单为主整体替换，并对既有名单做并集兜底（不丢历史），正确上报「是否真实变化」以触发落盘。
 * </p>
 */
@DisplayName("Session 动态工具名单存储与并集兜底")
class SessionDynamicToolNamesTest {

	private static Session newSession() {
		return Session.create(Workspace.create("测试工作区", Path.of(".")), "agent", null);
	}

	@Test
	@DisplayName("存入全量有序名单并原样保有")
	void shouldReplaceWithOrderedList() {
		Session session = newSession();

		assertThat(session.replaceDynamicToolNames(List.of("WebSearch", "Grep"))).isTrue();
		assertThat(session.dynamicToolNames()).containsExactly("WebSearch", "Grep");
	}

	@Test
	@DisplayName("并集兜底：新名单缺失的历史工具不被丢弃，按既有顺序保留在前")
	void shouldUnionKeepMissingHistory() {
		Session session = newSession();
		session.replaceDynamicToolNames(List.of("WebSearch", "Grep"));

		// 新名单 [Grep, Bash] 缺 WebSearch → 并集兜底以既有 [WebSearch,Grep] 为基，追加 Bash
		assertThat(session.replaceDynamicToolNames(List.of("Grep", "Bash"))).isTrue();
		assertThat(session.dynamicToolNames()).containsExactly("WebSearch", "Grep", "Bash");
	}

	@Test
	@DisplayName("正常路径：新名单为既有超集时退化为新名单原序（不引入兜底乱序）")
	void shouldDegradeToProvidedOrderWhenSuperset() {
		Session session = newSession();
		session.replaceDynamicToolNames(List.of("WebSearch", "Grep"));

		// ToolStore 名单 [WebSearch, Grep, Bash] 是既有超集 → 结果即该名单原序，兜底为空
		session.replaceDynamicToolNames(List.of("WebSearch", "Grep", "Bash"));
		assertThat(session.dynamicToolNames()).containsExactly("WebSearch", "Grep", "Bash");
	}

	@Test
	@DisplayName("名单未变化时返回 false 且名单不变")
	void shouldReturnFalseWhenNoChange() {
		Session session = newSession();
		session.replaceDynamicToolNames(List.of("WebSearch"));

		assertThat(session.replaceDynamicToolNames(List.of("WebSearch"))).isFalse();
		// null/空名单触发并集兜底：既有名单保留，无变化 → false
		assertThat(session.replaceDynamicToolNames(null)).isFalse();
		assertThat(session.replaceDynamicToolNames(List.of())).isFalse();
		assertThat(session.dynamicToolNames()).containsExactly("WebSearch");
	}

	@Test
	@DisplayName("重构后名单与新增数据一致（持久化 round-trip 前置）")
	void shouldRoundTripThroughReconstitute() {
		Session session = newSession();
		session.replaceDynamicToolNames(List.of("WebSearch", "Grep"));

		Session restored = Session.reconstitute(session.id(), session.title(), session.status(), session.workspaceId(),
				session.subpath(), session.agent(), session.model(), session.permissionMode(), session.prePlanMode(),
				session.timestamps(), session.revert(), session.parentInfo(), session.lastCompactionCursor(),
				session.ttsEnabled(), session.toolMode(), session.dynamicToolNames());

		assertThat(restored.dynamicToolNames()).containsExactly("WebSearch", "Grep");
	}

}