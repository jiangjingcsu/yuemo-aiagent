package com.yuemo.ai.chat.domain.model.chatcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.yuemo.ai.chat.domain.model.capability.tool.ToolDefinition;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@link ToolStore} 单元测试。
 * <p>
 * 覆盖「已加载工具」判定与集合视图：
 * </p>
 * <ul>
 * <li>{@link ToolStore#loadedToolNames()}：固定注入 ∪ 搜索模式动态装载的并集视图</li>
 * <li>{@link ToolStore#isLoadedTool}：与 {@code loadedToolNames} 口径一致</li>
 * <li>{@link ToolStore#combinedText()}：token 预算口径与实际注入对齐（固定 ∪ 动态）</li>
 * <li>不可变快照语义：返回集合后续修改不影响 ToolStore 内部状态</li>
 * </ul>
 * <p>
 * 不启动 Spring 容器，纯领域模型测试。
 * </p>
 */
@DisplayName("ToolStore 已加载工具")
class ToolStoreTest {

	/** 创建 ToolStore，使用空白名单与空定义（本测试仅关心 loadedToolNames，不涉及白名单/定义） */
	private static ToolStore newStore() {
		ToolStore store = new ToolStore();
		store.initialize(ToolWhitelist.none(), List.of(), Set.of(), Set.of());
		return store;
	}

	/** 创建 ToolStore，构建时注入给定固定工具集（省略动态集） */
	private static ToolStore newStoreWithFixed(Set<String> fixed) {
		ToolStore store = new ToolStore();
		store.initialize(ToolWhitelist.none(), List.of(), fixed, Set.of());
		return store;
	}

	@Nested
	@DisplayName("loadedToolNames 集合视图")
	class LoadedToolNames {

		@Test
		@DisplayName("初始状态返回空集")
		void shouldBeEmptyInitially() {
			assertThat(newStore().loadedToolNames()).isEmpty();
		}

		@Test
		@DisplayName("仅固定注入时返回固定工具集")
		void shouldReturnFixedOnly() {
			ToolStore store = newStoreWithFixed(Set.of("Read", "Bash"));

			assertThat(store.loadedToolNames()).containsExactlyInAnyOrder("Read", "Bash");
		}

		@Test
		@DisplayName("仅动态装载时返回动态工具集")
		void shouldReturnDynamicOnly() {
			ToolStore store = newStore();
			store.recordDynamicToolNames(Set.of("WebSearch"));

			assertThat(store.loadedToolNames()).containsExactly("WebSearch");
		}

		@Test
		@DisplayName("固定 ∪ 动态取并集")
		void shouldUnionFixedAndDynamic() {
			ToolStore store = newStoreWithFixed(Set.of("Read", "Bash"));
			store.recordDynamicToolNames(Set.of("WebSearch", "Bash"));

			// 固定与动态重叠的 Bash 只出现一次（并集语义）
			assertThat(store.loadedToolNames()).containsExactlyInAnyOrder("Read", "Bash", "WebSearch");
		}

		@Test
		@DisplayName("null 入参视为空集，不抛异常")
		void shouldTolerateNull() {
			ToolStore store = newStore();
			store.recordDynamicToolNames(null);

			assertThat(store.loadedToolNames()).isEmpty();
		}

		@Test
		@DisplayName("返回不可变快照，外部修改不影响内部状态")
		void shouldReturnImmutableSnapshot() {
			ToolStore store = newStoreWithFixed(Set.of("Read"));

			Set<String> snapshot = store.loadedToolNames();
			assertThat(snapshot).containsExactly("Read");

			// 返回集合不可变，语义上不允许修改
			assertThatThrownBy(() -> snapshot.add("Bash")).isInstanceOf(UnsupportedOperationException.class);
			// 内部状态未被破坏
			assertThat(store.loadedToolNames()).containsExactly("Read");
		}

	}

	@Nested
	@DisplayName("loadedToolNames 与 isLoadedTool 口径一致性")
	class ConsistencyWithIsLoadedTool {

		@Test
		@DisplayName("loadedToolNames 元素与 isLoadedTool=true 一一对应")
		void shouldBeConsistentWithIsLoadedTool() {
			ToolStore store = newStoreWithFixed(Set.of("Read", "Bash"));
			store.recordDynamicToolNames(Set.of("WebSearch"));

			Set<String> loaded = store.loadedToolNames();
			for (String name : loaded) {
				assertThat(store.isLoadedTool(name)).as("已加载集合中的 %s 应判定为已加载", name).isTrue();
			}
			// 未加载工具不应出现
			assertThat(store.isLoadedTool("Workflow")).isFalse();
			assertThat(store.isLoadedTool("UnknownTool")).isFalse();
		}

		@Test
		@DisplayName("动态装载的工具同样计入已加载（等同固定注入）")
		void shouldTreatDynamicAsLoaded() {
			ToolStore store = newStore();
			store.recordDynamicToolNames(Set.of("WebSearch"));

			assertThat(store.isLoadedTool("WebSearch")).isTrue();
			assertThat(store.loadedToolNames()).contains("WebSearch");
		}

	}

	@Nested
	@DisplayName("动态工具保序与合并语义")
	class DynamicToolOrderAndMerge {

		@Test
		@DisplayName("orderStable 内置工具在前、MCP 工具在后，各自字典序")
		void shouldOrderBuiltinBeforeMcp() {
			Set<String> ordered = ToolStore.orderStable(Set.of("mcp__b", "Bash", "mcp__a", "Read"));

			// 内置工具（Bash、Read）在前且字典序，MCP 工具（mcp__a、mcp__b）在后且字典序
			assertThat(ordered).containsExactly("Bash", "Read", "mcp__a", "mcp__b");
		}

		@Test
		@DisplayName("loadedToolNames 固定工具在前、动态工具按装载顺序在后")
		void shouldKeepFixedBeforeDynamicInOrder() {
			ToolStore store = newStoreWithFixed(Set.of("Read", "Bash"));
			// LinkedHashSet 保证迭代顺序 = 装载顺序
			store.recordDynamicToolNames(new LinkedHashSet<>(List.of("WebSearch", "Grep")));

			// 固定工具集在构建时已按 orderStable 稳定排序（内置在前、MCP 在后、各自字典序）；
			// 本处只断言动态工具全部排在固定工具之后且保序
			List<String> loaded = new ArrayList<>(store.loadedToolNames());
			assertThat(loaded).hasSize(4);
			// 动态工具按装载顺序排在最后
			assertThat(loaded).endsWith("WebSearch", "Grep");
			// 固定工具在动态工具之前
			assertThat(loaded.subList(0, 2)).containsExactly("Bash", "Read");
		}

		@Test
		@DisplayName("recordDynamicToolNames 多次调用按追加顺序合并而非替换，返回值即变更信号")
		void shouldMergeInsteadOfReplace() {
			ToolStore store = newStore();
			// 第一次记录：真实合并，返回合并后全量名单（保序）
			Set<String> first = store.recordDynamicToolNames(new LinkedHashSet<>(List.of("WebSearch")));
			assertThat(first).containsExactly("WebSearch");
			// 第二次调用追加 Grep，WebSearch 已存在跳过（保序去重），不覆盖既有名单；返回最新全量名单
			Set<String> second = store.recordDynamicToolNames(new LinkedHashSet<>(List.of("Grep", "WebSearch")));
			assertThat(second).containsExactly("WebSearch", "Grep");
			// 与 loadedToolNames 口径一致（newStore 无固定工具，loaded 即动态部分）
			assertThat(store.loadedToolNames()).containsExactly("WebSearch", "Grep");
		}

		@Test
		@DisplayName("空集/null 动态名单是 no-op，返回 null 且不清空既有名单")
		void shouldIgnoreEmptyOnMerge() {
			ToolStore store = newStore();
			Set<String> first = store.recordDynamicToolNames(new LinkedHashSet<>(List.of("WebSearch")));
			assertThat(first).containsExactly("WebSearch");

			// 空集 / null 无真实合并：返回 null（编排层据此不落盘、不推事件）
			assertThat(store.recordDynamicToolNames(Set.of())).isNull();
			assertThat(store.recordDynamicToolNames(null)).isNull();

			assertThat(store.loadedToolNames()).containsExactly("WebSearch");
		}

		@Test
		@DisplayName("重复装载已存在工具返回 null（无变化即无变更信号）")
		void shouldReturnNullWhenNoNewTool() {
			ToolStore store = newStore();
			store.recordDynamicToolNames(new LinkedHashSet<>(List.of("WebSearch")));
			// 再次装载同一工具：无真实合并，返回 null
			assertThat(store.recordDynamicToolNames(new LinkedHashSet<>(List.of("WebSearch")))).isNull();
		}

	}

	@Nested
	@DisplayName("combinedText 预算口径与实际注入对齐")
	class CombinedText {

		/** 构造带固定工具 + 动态工具 + 全量定义的 ToolStore。 */
		private static ToolStore storeWithDefinitions(Set<String> fixed, Set<String> dynamic) {
			ToolStore store = new ToolStore();
			store.initialize(ToolWhitelist.none(), List.of(new ToolDefinition("Read", "读文件", "{}"),
					new ToolDefinition("WebSearch", "网络搜索", "{q}"), new ToolDefinition("Grep", "全文搜索", "{pattern}")),
					fixed, dynamic);
			return store;
		}

		@Test
		@DisplayName("仅固定工具时只统计固定工具定义")
		void shouldCountOnlyFixedWhenNoDynamic() {
			ToolStore store = storeWithDefinitions(Set.of("Read"), Set.of());

			String text = store.combinedText();
			assertThat(text).contains("name: Read");
			assertThat(text).doesNotContain("WebSearch").doesNotContain("Grep");
		}

		@Test
		@DisplayName("动态装载后 combinedText 计入动态工具定义（SEARCH 模式预算随装载增长）")
		void shouldCountDynamicToolAfterLoaded() {
			ToolStore store = storeWithDefinitions(Set.of("Read"), Set.of());
			store.recordDynamicToolNames(Set.of("WebSearch"));

			String text = store.combinedText();
			// 已加载（固定 ∪ 动态）工具定义全部计入，未装载的 Grep 不计入
			assertThat(text).contains("name: Read").contains("name: WebSearch");
			assertThat(text).doesNotContain("Grep");
		}

		@Test
		@DisplayName("已加载集为空时回退全量定义（REST snapshot 场景不低估）")
		void shouldFallbackToAllWhenNothingLoaded() {
			ToolStore store = storeWithDefinitions(Set.of(), Set.of());

			String text = store.combinedText();
			assertThat(text).contains("name: Read").contains("name: WebSearch").contains("name: Grep");
		}

	}

}