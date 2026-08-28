package com.yuemo.ai.chat.domain.model.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryStatus;
import com.yuemo.ai.chat.domain.enums.MemoryType;

/**
 * {@link MemoryQuery} 查询条件工厂单元测试。
 * <p>
 * 对齐设计文档 §6.5 召回范围规则：
 * <ul>
 * <li>Agent 主动查询（forAgent）：包含会话历史类、阈值 0.6</li>
 * <li>列表查询（forList/forListAll/forKeywordSearch）：按状态/类型/作用域过滤</li>
 * </ul>
 * </p>
 */
@DisplayName("MemoryQuery 查询条件工厂")
class MemoryQueryTest {

	@Test
	void forAgent无工作区退化为全库() {
		MemoryQuery q = MemoryQuery.forAgent("查询文本", 10);
		assertThat(q.query()).isEqualTo("查询文本");
		assertThat(q.topK()).isEqualTo(10);
		assertThat(q.similarityThreshold()).isEqualTo(0.6);
		assertThat(q.excludeSessionTypes()).isFalse();
		assertThat(q.workspaceId()).isNull();
		assertThat(q.includeGlobal()).isFalse();
	}

	@Test
	void forAgent带工作区限定GLOBAL加当前工作区() {
		MemoryQuery q = MemoryQuery.forAgent("查询文本", "ws-1", 10);
		assertThat(q.workspaceId()).isEqualTo("ws-1");
		assertThat(q.includeGlobal()).isTrue();
	}

	@Test
	void forList携带状态过滤() {
		MemoryQuery q = MemoryQuery.forList("ws-1", List.of(MemoryStatus.ACTIVE, MemoryStatus.ARCHIVED));
		assertThat(q.statuses()).containsExactly(MemoryStatus.ACTIVE, MemoryStatus.ARCHIVED);
		assertThat(q.workspaceId()).isEqualTo("ws-1");
		assertThat(q.query()).isNull();
	}

	@Test
	void forListAll携带类型作用域状态过滤() {
		MemoryQuery q = MemoryQuery.forListAll(null, List.of(MemoryType.USER_PREFERENCE), List.of(MemoryScope.GLOBAL),
				List.of(MemoryStatus.ACTIVE));
		assertThat(q.types()).containsExactly(MemoryType.USER_PREFERENCE);
		assertThat(q.scopes()).containsExactly(MemoryScope.GLOBAL);
		assertThat(q.statuses()).containsExactly(MemoryStatus.ACTIVE);
		assertThat(q.excludeSessionTypes()).isFalse();
		// 无工作区上下文：全量过滤，GLOBAL 可见性不生效
		assertThat(q.includeGlobal()).isFalse();
	}

	@Test
	void forListAll带工作区时GLOBAL记忆同时可见() {
		MemoryQuery q = MemoryQuery.forListAll("ws-1", null, null, List.of(MemoryStatus.ACTIVE));
		assertThat(q.workspaceId()).isEqualTo("ws-1");
		assertThat(q.includeGlobal()).isTrue();
	}

	@Test
	void forKeywordSearch携带搜索词与过滤() {
		MemoryQuery q = MemoryQuery.forKeywordSearch("关键词", "ws-1", List.of(MemoryType.PROJECT_PITFALL),
				List.of(MemoryStatus.ACTIVE), 20);
		assertThat(q.query()).isEqualTo("关键词");
		assertThat(q.workspaceId()).isEqualTo("ws-1");
		assertThat(q.types()).containsExactly(MemoryType.PROJECT_PITFALL);
		assertThat(q.statuses()).containsExactly(MemoryStatus.ACTIVE);
		assertThat(q.topK()).isEqualTo(20);
		// 指定工作区搜索：GLOBAL 记忆同时可见
		assertThat(q.includeGlobal()).isTrue();
	}

	@Test
	void forKeywordSearch无工作区时全库检索() {
		MemoryQuery q = MemoryQuery.forKeywordSearch("关键词", null, null, null, 20);
		assertThat(q.workspaceId()).isNull();
		assertThat(q.includeGlobal()).isFalse();
	}

	@Test
	void forDedup查重严格同命名空间不包含GLOBAL() {
		MemoryQuery q = MemoryQuery.forDedup("内容", MemoryScope.PROJECT, "ws-1", null, 1);
		assertThat(q.workspaceId()).isEqualTo("ws-1");
		assertThat(q.scopes()).containsExactly(MemoryScope.PROJECT);
		// 查重不得启用 GLOBAL 可见：保存 PROJECT 记忆不命中他工作区或 GLOBAL 记忆（防跨域覆盖）
		assertThat(q.includeGlobal()).isFalse();
	}

}
