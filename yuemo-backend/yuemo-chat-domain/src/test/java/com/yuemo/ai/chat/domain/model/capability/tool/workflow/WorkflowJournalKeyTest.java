package com.yuemo.ai.chat.domain.model.capability.tool.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link WorkflowJournalKey} 确定性 key 生成单元测试。
 * <p>
 * 核心不变量：语义相同的调用永远得到相同 key（journal 回放命中的前提）； 仅展示字段（label/phase）由调用方剔除，本类只负责参数内容的稳定化。
 * </p>
 */
@DisplayName("工作流 journal key")
class WorkflowJournalKeyTest {

	@Test
	void 相同输入产生相同key() {
		String k1 = WorkflowJournalKey.commit("do-a", Map.of("model", "gpt-4o"));
		String k2 = WorkflowJournalKey.commit("do-a", Map.of("model", "gpt-4o"));

		assertThat(k1).isEqualTo(k2).hasSize(64);
	}

	@Test
	void prompt不同则key不同() {
		String k1 = WorkflowJournalKey.commit("do-a", Map.of("model", "gpt-4o"));
		String k2 = WorkflowJournalKey.commit("do-b", Map.of("model", "gpt-4o"));

		assertThat(k1).isNotEqualTo(k2);
	}

	@Test
	void map键顺序不影响key() {
		Map<String, Object> a = Map.of("prompt", "p", "maxTokens", 100);
		Map<String, Object> b = Map.of("maxTokens", 100, "prompt", "p");

		assertThat(WorkflowJournalKey.commit("x", a)).isEqualTo(WorkflowJournalKey.commit("x", b));
	}

	@Test
	void 嵌套map与list稳定化() {
		Map<String, Object> opts = Map.of("schema", Map.of("type", "object", "required", List.of("k")), "extra",
				List.of(1, "two", true));

		String k1 = WorkflowJournalKey.commit("x", opts);
		String k2 = WorkflowJournalKey.commit("x", opts);

		assertThat(k1).isEqualTo(k2);
	}

	@Test
	void 整数与整值浮点归一为同key() {
		// Double 1.0 与 Integer 1 语义等价，须产生相同 key（避免 JSON 解析 1 与 1.0 造成的不确定性）
		String k1 = WorkflowJournalKey.commit("x", Map.of("n", 1));
		String k2 = WorkflowJournalKey.commit("x", Map.of("n", 1.0));

		assertThat(k1).isEqualTo(k2);
	}

	@Test
	void 非整值浮点保持原样() {
		String k1 = WorkflowJournalKey.commit("x", Map.of("n", 1.25));
		String k2 = WorkflowJournalKey.commit("x", Map.of("n", 1.25));

		assertThat(k1).isEqualTo(k2);
		assertThat(WorkflowJournalKey.commit("x", Map.of("n", 1.25)))
			.isNotEqualTo(WorkflowJournalKey.commit("x", Map.of("n", 1.5)));
	}

	@Test
	void 字符串转义稳定() {
		String s1 = WorkflowJournalKey.commit("x", Map.of("v", "a\"b\\c"));
		String s2 = WorkflowJournalKey.commit("x", Map.of("v", "a\"b\\c"));

		assertThat(s1).isEqualTo(s2);
	}

	@Test
	void 布尔与null稳定化() {
		// Map.of 拒绝 null 值，用 HashMap 承载 null
		Map<String, Object> withNull = new java.util.HashMap<>();
		withNull.put("flag", true);
		withNull.put("absent", null);

		String k1 = WorkflowJournalKey.commit("x", withNull);
		String k2 = WorkflowJournalKey.commit("x", withNull);

		assertThat(k1).isEqualTo(k2);
		assertThat(WorkflowJournalKey.commit("x", Map.of("flag", true)))
			.isNotEqualTo(WorkflowJournalKey.commit("x", Map.of("flag", false)));
	}

	@Test
	void 不支持的值类型抛异常() {
		assertThatThrownBy(() -> WorkflowJournalKey.commit("x", Map.of("v", new Object())))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("不支持值类型");
	}

}